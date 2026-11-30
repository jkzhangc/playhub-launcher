"""所有清理测试仅使用临时目录和模拟回收，绝不回收用户文件。"""
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
import threading
import unittest
from unittest.mock import Mock, patch
import zipfile

from playhub.core import DownloadError, FileEntry, StateStore, hash_file
from playhub.game_update_policy import make_update_plan, prepare_cleanup, execute_cleanup
from playhub.manager import DownloadManager


class UpdatePolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.store = StateStore(self.root / 'state')
        self.p2p = patch('playhub.manager.TorrentEngine')
        self.p2p.start()
        self.addCleanup(self.p2p.stop)
        self.manager = DownloadManager(self.store)
        self.addCleanup(self.manager.close)
        self.old_root = self.root / 'downloads' / 'installed' / 'old-game'
        self.old_root.mkdir(parents=True)
        (self.old_root / 'Game.exe').write_bytes(b'old program fixture')
        (self.old_root / 'data.bin').write_bytes(b'old data fixture')
        self.records = [self.record(path) for path in sorted(self.old_root.iterdir())]
        self.game = {'id': 'game', 'name': '游戏', 'platform': 'windows',
                     'installed_version': '1.0', 'version': '1.0',
                     'install_directory': str(self.old_root), 'executable': str(self.old_root / 'Game.exe')}
        self.old_task = {'id': 'old', 'status': 'complete', 'directory': str(self.root / 'downloads'),
                         'install': {'game_id': 'game', 'version': '1.0'},
                         'installed': {'directory': str(self.old_root), 'executable': self.game['executable'],
                                       'files': deepcopy(self.records), 'game_id': 'game'},
                         'owned_files': deepcopy(self.records)}
        self.game['installation_manifest'] = {**deepcopy(self.old_task['installed']), 'version': '1.0', 'task_id': 'old'}
        self.store.data['library'] = [self.game]
        self.store.data['tasks'] = [self.old_task]

    @staticmethod
    def record(path):
        return {'path': str(path), 'bytes': path.stat().st_size, 'sha256': hash_file(path)}

    def add_task(self, choice='no', version='2.0', enabled=True):
        plan = make_update_plan(self.game, self.store.data['tasks'], choice)
        with patch.object(self.manager, 'start_next'):
            return self.manager.add([FileEntry('zip', 'game.zip', 4, 'https://example.invalid/game.zip')],
                                    self.root / 'new-download', deferred=True,
                                    install={'game_id': 'game', 'version': version, 'enabled': enabled,
                                             'executable': 'Game.exe', 'update_plan': plan,
                                             'catalog_game': {'id': 'game', 'platform': 'windows', 'version': version}})

    @staticmethod
    def download(entry, directory, *_):
        destination = directory / entry.path
        destination.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(destination, 'w') as archive:
            archive.writestr('Game.exe', b'new program fixture')
            archive.writestr('data.bin', b'new data fixture')
        return UpdatePolicyTests.record(destination)

    def run_task(self, task):
        with patch('playhub.manager.download_file', side_effect=self.download), patch.object(self.manager, 'start_next'):
            self.manager._run(task, threading.Event())
        return task

    def successful(self, **kwargs):
        return self.run_task(self.add_task(**kwargs))

    def test_choices_and_cancel_do_not_mutate_input(self):
        before = deepcopy(self.game)
        self.assertIsNone(make_update_plan(self.game, [self.old_task], 'cancel'))
        for choice in ('yes', '是', 'keep'):
            self.assertEqual(make_update_plan(self.game, [self.old_task], choice)['choice'], 'keep')
        for choice in ('no', '否', 'cleanup'):
            self.assertEqual(make_update_plan(self.game, [self.old_task], choice)['choice'], 'cleanup')
        self.assertEqual(self.game, before)
        self.assertEqual(len(self.store.data['tasks']), 1)
        with self.assertRaises(ValueError):
            make_update_plan(self.game, [self.old_task], 'maybe')

    def test_plan_is_deep_snapshot(self):
        plan = make_update_plan(self.game, [self.old_task], 'no')
        self.game['installed_version'] = 'changed'
        self.old_task['owned_files'][0]['bytes'] = 999
        self.assertEqual(plan['game_snapshot']['installed_version'], '1.0')
        self.assertNotEqual(plan['old_installation']['files'][0]['bytes'], 999)

    def test_success_persists_manifest_before_cleanup_without_recycling(self):
        with patch('playhub.task_files.backup_and_recycle') as recycle:
            task = self.successful()
            recycle.assert_not_called()
        self.assertEqual(task['status'], 'complete')
        self.assertEqual(task['old_version_cleanup']['status'], 'pending')
        self.assertEqual(set(prepare_cleanup(self.store, task)), {item['path'] for item in self.records})
        loaded = StateStore(self.store.root)
        manifest = loaded.data['library'][0]['installation_manifest']
        self.assertEqual(manifest['version'], '2.0')
        self.assertEqual(manifest['task_id'], task['id'])
        self.assertEqual(len(manifest['files']), 2)
        self.assertTrue(all(Path(item['path']).is_file() for item in self.records))

    def test_keep_choice_records_backup_without_cleanup(self):
        task = self.successful(choice='yes')
        self.assertNotIn('old_version_cleanup', task)
        self.assertEqual(task['retained_versions'][0]['directory'], str(self.old_root))
        self.assertEqual(self.game['backup_versions'][0]['choice'], 'keep')
        self.assertEqual(prepare_cleanup(self.store, task), [])

    def test_unknown_save_files_are_never_selected_or_removed(self):
        save = self.old_root / 'saves' / 'slot.dat'
        save.parent.mkdir()
        save.write_bytes(b'user save')
        extra = self.old_root / 'unknown.dll'
        extra.write_bytes(b'user plugin')
        task = self.successful()
        self.assertNotIn(str(save), prepare_cleanup(self.store, task))
        self.assertNotIn(str(extra), prepare_cleanup(self.store, task))
        with patch('playhub.task_files.backup_and_recycle', side_effect=self.fake_recycle):
            result = execute_cleanup(self.store, task, confirmed=True)
        self.assertEqual(result['status'], 'complete')
        self.assertEqual(save.read_bytes(), b'user save')
        self.assertEqual(extra.read_bytes(), b'user plugin')
        self.assertTrue(self.old_root.is_dir())
        self.assertEqual(task['retained_versions'][0]['status'], 'recycled')

    def fake_recycle(self, root, files, expected_records=None):
        self.assertEqual(root, self.store.root)
        self.assertLessEqual(len(files), 10)
        for name in files:
            path = Path(name)
            self.assertTrue(path.is_relative_to(self.root))
            path.unlink()
        return self.root / 'mock-backup'

    def test_modified_file_stops_all_cleanup(self):
        task = self.successful()
        path = Path(self.records[-1]['path'])
        path.write_bytes(b'changed')
        with patch('playhub.task_files.backup_and_recycle') as recycle:
            with self.assertRaises(DownloadError):
                prepare_cleanup(self.store, task)
            result = execute_cleanup(self.store, task, confirmed=True)
            recycle.assert_not_called()
        self.assertEqual(result['status'], 'pending')
        self.assertTrue(result['error'])
        self.assertEqual(task['status'], 'complete')
        self.assertTrue(all(Path(item['path']).exists() for item in self.records))

    def test_same_size_modified_file_is_rejected_by_hash(self):
        task = self.successful()
        path = Path(self.records[0]['path'])
        path.write_bytes(b'x' * path.stat().st_size)
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_changed_file_before_plan_disables_cleanup(self):
        Path(self.records[0]['path']).write_bytes(b'changed')
        plan = make_update_plan(self.game, [self.old_task], 'no')
        self.assertFalse(plan['cleanup_available'])

    def test_failed_install_keeps_old_files_without_cleanup(self):
        task = self.add_task()
        task['install']['executable'] = 'Missing.exe'
        self.run_task(task)
        self.assertNotIn('old_version_cleanup', task)
        self.assertEqual(self.game['installed_version'], '1.0')
        self.assertTrue(Path(self.records[0]['path']).exists())

    def test_download_failure_never_offers_cleanup(self):
        task = self.add_task()
        with patch('playhub.manager.download_file', side_effect=DownloadError('模拟失败')), patch.object(self.manager, 'start_next'):
            self.manager._run(task, threading.Event())
        self.assertEqual(task['status'], 'error')
        self.assertNotIn('old_version_cleanup', task)
        self.assertEqual(self.game['installed_version'], '1.0')

    def test_download_only_never_changes_game_or_offers_cleanup(self):
        task = self.successful(enabled=False)
        self.assertEqual(self.game['installed_version'], '1.0')
        self.assertNotIn('old_version_cleanup', task)
        self.assertNotIn('installed', task)

    def test_same_downgrade_and_unknown_versions_never_offer_cleanup(self):
        for version in ('1.0', '0.9', 'nightly', ''):
            with self.subTest(version=version):
                task = self.add_task(version=version)
                self.run_task(task)
                self.assertNotIn('old_version_cleanup', task)
                self.game.update(installed_version='1.0', install_directory=str(self.old_root),
                                 executable=str(self.old_root / 'Game.exe'),
                                 installation_manifest={**deepcopy(self.old_task['installed']), 'version': '1.0', 'task_id': 'old'})

    def test_legacy_tasks_without_ownership_manual_and_favorites_keep_files(self):
        for change in ('ownership', 'installed_version', 'local_only', 'executable'):
            game, task = deepcopy(self.game), deepcopy(self.old_task)
            if change == 'ownership':
                task.pop('owned_files')
            elif change == 'local_only':
                game['local_only'] = True
            else:
                game.pop(change)
            with self.subTest(change=change):
                self.assertFalse(make_update_plan(game, [task], 'no')['cleanup_available'])
        self.assertFalse(make_update_plan({'id': 'new'}, [], 'no')['cleanup_available'])

    def test_active_old_task_blocks_plan_and_cleanup(self):
        task = self.successful()
        for status in ('queued', 'downloading', 'installing'):
            self.old_task['status'] = status
            with self.assertRaises(DownloadError):
                make_update_plan(task['install']['update_plan']['game_snapshot'], [self.old_task], 'no')
            with self.assertRaises(DownloadError):
                prepare_cleanup(self.store, task)
        self.old_task['status'] = 'complete'

    def test_cleanup_requires_separate_confirmation(self):
        task = self.successful()
        for confirmed in (False, None, 'yes', 1):
            with self.assertRaises(DownloadError):
                execute_cleanup(self.store, task, confirmed=confirmed)
        self.assertTrue(Path(self.records[0]['path']).exists())

    def test_backup_failure_keeps_pending_and_successful_update(self):
        task = self.successful()
        with patch('playhub.task_files.backup_and_recycle', side_effect=OSError('备份失败')):
            result = execute_cleanup(self.store, task, confirmed=True)
        self.assertEqual(result['status'], 'pending')
        self.assertIn('备份失败', result['error'])
        self.assertEqual(result['progress'], 0)
        self.assertEqual(task['status'], 'complete')
        self.assertEqual(self.game['installed_version'], '2.0')
        self.assertTrue(all(Path(item['path']).exists() for item in self.records))

    def test_cleanup_batches_at_most_ten_and_persists_progress(self):
        for index in range(23):
            path = self.old_root / ('asset-' + str(index) + '.bin')
            path.write_bytes(str(index).encode())
            self.old_task['installed']['files'].append(self.record(path))
            self.old_task['owned_files'].append(self.record(path))
        self.game['installation_manifest']['files'] = deepcopy(self.old_task['installed']['files'])
        task = self.successful()
        sizes = []
        def recycle(root, files, expected_records=None):
            sizes.append(len(files))
            persisted = StateStore(self.store.root)
            latest = next(item for item in persisted.data['tasks'] if item['id'] == task['id'])
            self.assertEqual(latest['old_version_cleanup']['progress'], sum(sizes[:-1]))
            return self.fake_recycle(root, files)
        with patch('playhub.task_files.backup_and_recycle', side_effect=recycle):
            result = execute_cleanup(self.store, task, confirmed=True)
        self.assertEqual(sizes, [10, 10, 5])
        self.assertEqual(result['progress'], 25)
        self.assertEqual(result['status'], 'complete')
        self.assertTrue(Path(self.game['executable']).is_file())
        self.assertTrue(self.old_root.is_dir())

    def test_second_batch_failure_preserves_prior_progress(self):
        for index in range(10):
            path = self.old_root / ('extra-' + str(index))
            path.write_bytes(b'fixture')
            self.old_task['installed']['files'].append(self.record(path))
            self.old_task['owned_files'].append(self.record(path))
        self.game['installation_manifest']['files'] = deepcopy(self.old_task['installed']['files'])
        task = self.successful()
        calls = 0
        def recycle(root, files, expected_records=None):
            nonlocal calls
            calls += 1
            if calls == 2:
                raise OSError('第二批备份失败')
            return self.fake_recycle(root, files)
        with patch('playhub.task_files.backup_and_recycle', side_effect=recycle):
            result = execute_cleanup(self.store, task, confirmed=True)
        self.assertEqual(result['progress'], 10)
        self.assertEqual(result['status'], 'pending')
        self.assertEqual(len(prepare_cleanup(self.store, task)), 2)

    def test_root_and_new_directory_and_shared_game_are_blocked(self):
        task = self.successful()
        old = task['install']['update_plan']['old_installation']
        original = old['directory']
        for directory in (str(Path(original).anchor), task['installed']['directory']):
            old['directory'] = directory
            with self.assertRaises(DownloadError):
                prepare_cleanup(self.store, task)
        old['directory'] = original
        self.store.data['library'].append({'id': 'other', 'install_directory': str(self.old_root)})
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_changed_manifest_and_ownership_rejected(self):
        task = self.successful()
        self.old_task['owned_files'][0]['sha256'] = '0' * 64
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_escaping_record_is_rejected(self):
        outside = self.root / 'outside.exe'
        outside.write_bytes(b'outside')
        record = self.record(outside)
        self.old_task['installed']['files'].append(record)
        self.old_task['owned_files'].append(record)
        self.game['installation_manifest']['files'].append(record)
        self.assertFalse(make_update_plan(self.game, [self.old_task], 'no')['cleanup_available'])
        self.assertEqual(outside.read_bytes(), b'outside')

    def test_symlink_directory_never_becomes_cleanup_target(self):
        linked = self.old_root.parent / 'linked'
        try:
            linked.symlink_to(self.old_root, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest('此环境不允许创建符号链接')
        game, task = deepcopy(self.game), deepcopy(self.old_task)
        game['install_directory'] = str(linked)
        game['executable'] = str(linked / 'Game.exe')
        task['installed']['directory'] = str(linked)
        task['installed']['executable'] = game['executable']
        task['installed']['files'] = [{**item, 'path': str(linked / Path(item['path']).name)} for item in self.records]
        task['owned_files'] = deepcopy(task['installed']['files'])
        game.pop('installation_manifest')
        self.assertFalse(make_update_plan(game, [task], 'no')['cleanup_available'])

    def test_windows_reparse_point_attribute_is_blocked(self):
        from playhub.game_update_policy import _plain
        info = Mock(st_mode=0o100644, st_file_attributes=0x400)
        with patch.object(Path, 'lstat', return_value=info):
            with self.assertRaises(DownloadError):
                _plain(self.old_root / 'Game.exe')

    def test_android_same_id_is_never_overwritten_or_used_as_old_install(self):
        android = {'id': 'game', 'platform': 'android', 'installed_version': '8.0', 'name': 'Android 游戏'}
        self.store.data['library'].insert(0, android)
        task = self.successful()
        self.assertEqual(android['installed_version'], '8.0')
        self.assertEqual(self.game['installed_version'], '2.0')
        self.assertEqual(len(prepare_cleanup(self.store, task)), 2)
        self.assertFalse(make_update_plan({**deepcopy(self.game), 'platform': 'android'}, [self.old_task], 'no')['cleanup_available'])

    def test_android_task_cannot_register_windows_launch(self):
        task = self.add_task()
        task['install']['catalog_game']['platform'] = 'android'
        self.run_task(task)
        self.assertEqual(self.game['installed_version'], '1.0')
        self.assertNotIn('installed', task)
        self.assertNotIn('old_version_cleanup', task)

    def test_non_unique_launch_packages_cannot_be_cleaned(self):
        task = self.successful()
        task['extracted_packages'].append(deepcopy(task['installed']))
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_new_install_modified_after_success_blocks_cleanup(self):
        task = self.successful()
        Path(task['installed']['executable']).write_bytes(b'modified new version')
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_other_task_sharing_owned_file_blocks_cleanup(self):
        task = self.successful()
        self.store.data['tasks'].append({'id': 'shared', 'status': 'complete',
                                         'owned_files': [deepcopy(self.records[0])]})
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_snapshot_tampering_blocks_cleanup(self):
        task = self.successful()
        task['install']['update_plan']['game_snapshot']['installed_version'] = '0.1'
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_extraction_cancel_preserves_old_library_and_files(self):
        task = self.add_task()
        stop = threading.Event()
        stop.set()
        with patch('playhub.manager.download_file', side_effect=self.download), patch.object(self.manager, 'start_next'):
            self.manager._run(task, stop)
        self.assertEqual(self.game['installed_version'], '1.0')
        self.assertNotIn('old_version_cleanup', task)
        self.assertTrue(all(Path(item['path']).is_file() for item in self.records))

    def test_manifest_is_saved_before_cleanup_registration(self):
        from playhub.game_update_policy import record_update_result
        def verify(store, task, old):
            saved = StateStore(store.root)
            installed = saved.data['library'][0]['installation_manifest']
            self.assertEqual(installed['task_id'], task['id'])
            self.assertEqual(installed['version'], '2.0')
            return record_update_result(store, task, old)
        with patch('playhub.game_update_policy.record_update_result', side_effect=verify):
            task = self.successful()
        self.assertNotIn('update_policy_error', task)
        self.assertIn('old_version_cleanup', task)

    def test_reparse_directory_never_selected_for_cleanup(self):
        task = self.successful()
        original = Path.lstat
        def lstat(path, *args, **kwargs):
            if path == self.old_root:
                return Mock(st_mode=0o040755, st_file_attributes=0x400)
            return original(path, *args, **kwargs)
        with patch.object(Path, 'lstat', lstat):
            with self.assertRaises(DownloadError):
                prepare_cleanup(self.store, task)

    def test_modified_new_manifest_cannot_trigger_cleanup(self):
        task = self.successful()
        self.game['installation_manifest']['task_id'] = 'another-task'
        with self.assertRaises(DownloadError):
            prepare_cleanup(self.store, task)

    def test_policy_failure_does_not_fail_successful_update(self):
        with patch('playhub.game_update_policy.record_update_result', side_effect=ValueError('模拟策略失败')):
            task = self.successful()
        self.assertEqual(task['status'], 'complete')
        self.assertEqual(self.game['installed_version'], '2.0')
        self.assertIn('模拟策略失败', task['update_policy_error'])
        self.assertTrue(Path(self.records[0]['path']).exists())


if __name__ == '__main__':
    unittest.main()
