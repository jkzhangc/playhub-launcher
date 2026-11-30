import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

os.environ.setdefault('QT_QPA_PLATFORM', 'offscreen')

from PySide6.QtWidgets import QApplication, QWidget, QVBoxLayout, QMessageBox, QLabel, QDialog, QCheckBox, QPushButton
from playhub.core import StateStore, VERSION
from playhub.github_delivery import MIRROR_REGISTRY, candidates
from playhub.ui import Launcher
from tests.test_github_delivery import ENTRY


class MirrorStateTests(unittest.TestCase):
    def test_pc_version(self):
        self.assertEqual(VERSION, '0.3.2')

    def test_new_install_has_no_third_party_hosts(self):
        with tempfile.TemporaryDirectory() as root:
            store = StateStore(Path(root))
            self.assertEqual(store.data['github_mode'], 'origin')
            self.assertEqual(store.data['github_mirrors'], [])
            self.assertEqual(len(candidates(ENTRY, store.data['github_mode'], store.data['github_mirrors'])), 1)

    def test_legacy_modes_and_ids_do_not_expand_on_reload(self):
        for mode, ids in (('smart', ['ghproxy']), ('auto', ['ghfast', 'ghproxy']),
                          ('mirror', ['ghproxy_net', 'ghproxy_net']), ('origin', ['unknown', 'ghfast']),
                          ('smart', [])):
            with self.subTest(mode=mode, ids=ids), tempfile.TemporaryDirectory() as root:
                path = Path(root)
                (path / 'state.json').write_text(json.dumps({'github_mode': mode, 'github_mirrors': ids}), encoding='utf-8')
                for _ in range(2):
                    store = StateStore(path)
                    self.assertEqual(store.data['github_mode'], mode)
                    self.assertEqual(store.data['github_mirrors'], ids)
                    store.save()

    def test_missing_legacy_ids_do_not_acquire_defaults(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)
            (path / 'state.json').write_text(json.dumps({'github_mode': 'smart'}), encoding='utf-8')
            store = StateStore(path)
            self.assertEqual(store.data['github_mode'], 'smart')
            self.assertEqual(store.data['github_mirrors'], [])


class MirrorSettingsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.store = StateStore(Path(self.temp.name))
        self.host = QWidget()
        self.host.store = self.store
        self.host.provider_states = {}
        for name in ('choose_default', 'save_settings', 'save_remote', 'save_github_delivery',
                     'github_release_dialog', 'show_benchmark', 'import_akams_dialog', 'notify'):
            setattr(self.host, name, Mock())
        self.layout = QVBoxLayout(self.host)

    def tearDown(self):
        self.host.close()
        self.host.deleteLater()
        self.app.processEvents()
        self.temp.cleanup()

    def render(self):
        Launcher.settings_content(self.host, self.layout)

    def save(self, answer=QMessageBox.Yes):
        with patch('playhub.ui.QMessageBox.question', return_value=answer) as question:
            Launcher.save_github_delivery(self.host)
        return question

    def test_all_entries_visible_but_manual_services_are_not_selectable(self):
        self.render()
        checks = self.host.github_mirror_checks
        self.assertEqual(set(checks), {'ghproxy', 'ghproxy_net', 'ghfast', 'bgithub', 'ur1', 'tuna'})
        self.assertFalse(any(check.isChecked() for check in checks.values()))
        text = '\n'.join(label.text() for label in self.host.findChildren(QLabel))
        for key in ('gitclone', 'gitee', 'akams'):
            self.assertIn(MIRROR_REGISTRY[key]['name'], text)
            self.assertNotIn(key, checks)
        self.assertIn('当前不可用', checks['ur1'].text())
        self.assertFalse(checks['ur1'].isEnabled())
        self.assertFalse(checks['bgithub'].isEnabled())
        self.assertIn('非通用代理', checks['tuna'].text())

    def test_save_all_selected_ids_with_privacy_confirmation_once(self):
        self.render()
        for check in self.host.github_mirror_checks.values():
            check.setChecked(True)
        self.host.github_mode.setCurrentIndex(self.host.github_mode.findData('mirror'))
        question = self.save()
        question.assert_called_once()
        self.assertIn('github.ur1.fun', question.call_args.args[2])
        expected = list(self.host.github_mirror_checks)
        reloaded = StateStore(self.store.root)
        self.assertEqual(reloaded.data['github_mirrors'], expected)
        self.assertEqual(reloaded.data['github_mode'], 'mirror')
        self.assertEqual(len(reloaded.data['github_mirror_hosts_confirmed']), 6)
        self.save().assert_not_called()

    def test_cancel_privacy_confirmation_does_not_change_state(self):
        self.render()
        self.host.github_mirror_checks['bgithub'].setChecked(True)
        self.host.github_mode.setCurrentIndex(self.host.github_mode.findData('auto'))
        before = dict(self.store.data)
        self.save(QMessageBox.No).assert_called_once()
        self.assertEqual(self.store.data, before)
        self.assertFalse(self.store.path.exists())
        self.host.notify.assert_not_called()

    def test_legacy_ids_and_order_stay_intact_until_user_changes_them(self):
        self.store.data.update(github_mode='smart', github_mirrors=['ghfast', 'ghproxy'])
        self.render()
        self.save().assert_not_called()
        self.assertEqual(self.store.data['github_mirrors'], ['ghfast', 'ghproxy'])
        self.assertEqual(self.store.data['github_mode'], 'smart')
        self.host.github_mirror_checks['ghproxy_net'].setChecked(True)
        self.save().assert_called_once()
        self.assertEqual(self.store.data['github_mirrors'], ['ghfast', 'ghproxy', 'ghproxy_net'])
        self.save().assert_not_called()
        self.assertEqual(StateStore(self.store.root).data['github_mirrors'], ['ghfast', 'ghproxy', 'ghproxy_net'])

    def test_selecting_new_host_in_origin_mode_still_requires_consent(self):
        self.render()
        self.host.github_mirror_checks['ur1'].setChecked(True)
        self.save(QMessageBox.No).assert_called_once()
        self.assertEqual(self.store.data['github_mirrors'], [])
        self.save().assert_called_once()
        self.assertEqual(self.store.data['github_mode'], 'origin')
        self.assertEqual(self.store.data['github_mirrors'], ['ur1'])
        self.host.github_mode.setCurrentIndex(self.host.github_mode.findData('smart'))
        self.save().assert_not_called()

    def test_removal_persists_and_does_not_reenable_nodes(self):
        self.store.data.update(github_mode='auto', github_mirrors=['bgithub', 'ghproxy_net'])
        self.render()
        self.host.github_mirror_checks['bgithub'].setChecked(False)
        self.save().assert_not_called()
        self.assertEqual(StateStore(self.store.root).data['github_mirrors'], ['ghproxy_net'])
        self.save().assert_not_called()
        self.assertEqual(self.store.data['github_mirrors'], ['ghproxy_net'])

    def test_akams_preview_is_unchecked_and_requires_domain_confirmation(self):
        from playhub.mirror_nodes import node_record
        node=node_record('mirror.public.net')
        self.host.route='settings';self.host.show_page=Mock()
        def job(work,done,failed):done([{'name':'第三方节点','host':'mirror.public.net'}])
        self.host.job=job
        def preview(dialog):
            choices=dialog.findChildren(QCheckBox)
            self.assertEqual(len(choices),1);self.assertFalse(choices[0].isChecked())
            self.assertIn('mirror.public.net',choices[0].text())
            self.assertNotIn('github_custom_mirrors',self.store.data)
            choices[0].setChecked(True)
            next(b for b in dialog.findChildren(QPushButton) if b.text()=='确认所选域名').click()
            return QDialog.Accepted
        with patch.object(QDialog,'exec',new=preview),patch.object(QMessageBox,'exec',return_value=QMessageBox.No):
            Launcher.import_akams_dialog(self.host)
        self.assertNotIn('github_custom_mirrors',self.store.data)
        with patch.object(QDialog,'exec',new=preview),patch.object(QMessageBox,'exec',return_value=QMessageBox.Yes):
            Launcher.import_akams_dialog(self.host)
        reloaded=StateStore(self.store.root)
        self.assertEqual(reloaded.data['github_custom_mirrors'],[node])
        self.assertEqual(reloaded.data['github_mirrors'],[node['id']])
        self.assertEqual(reloaded.data['github_mirror_hosts_confirmed'],['mirror.public.net'])
        self.assertEqual(reloaded.data['github_mode'],'origin')
        self.host.show_page.assert_called_once_with('settings')
        self.render()
        self.assertTrue(self.host.github_mirror_checks[node['id']].isChecked())
        self.host.github_mirror_checks[node['id']].setChecked(False)
        self.save().assert_not_called()
        self.assertEqual(self.store.data['github_mirrors'],[])
        self.assertEqual(self.store.data['github_custom_mirrors'],[node])

    def test_unknown_legacy_ids_are_preserved_but_not_activated(self):
        self.store.data.update(github_mode='smart', github_mirrors=['future_service', 'ghproxy'])
        self.render()
        self.save().assert_not_called()
        self.assertEqual(self.store.data['github_mirrors'], ['future_service', 'ghproxy'])
        self.assertEqual(len(candidates(ENTRY, 'mirror', self.store.data['github_mirrors'])), 2)


if __name__ == '__main__':
    unittest.main(verbosity=2)
