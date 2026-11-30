"""更新选择与显式确认后的保守清理；不运行程序、不递归删除。"""
from __future__ import annotations

from copy import deepcopy
from pathlib import Path
import re
import stat

from .core import DownloadError, hash_file
from .library_updates import compare_versions


_ACTIVE = {'queued', 'downloading', 'installing'}
_CHOICES = {'yes': 'keep', '是': 'keep', 'keep': 'keep', 'retain': 'keep',
            'no': 'cleanup', '否': 'cleanup', 'cleanup': 'cleanup',
            'cancel': 'cancel', '取消': 'cancel'}


def _platform(value):
    return str((value or {}).get('platform') or 'windows').lower()


def _path(value):
    if not isinstance(value, str) or not value:
        raise DownloadError('缺少明确的绝对路径，保留旧文件。')
    path = Path(value)
    if not path.is_absolute() or '..' in path.parts:
        raise DownloadError('路径不是可信绝对路径，保留旧文件：' + value)
    return path


def _key(path):
    return str(path).replace('\\', '/').rstrip('/').casefold()


def _within(path, root):
    child, parent = _key(path), _key(root)
    return child == parent or child.startswith(parent + '/')


def _overlap(left, right):
    return _within(left, right) or _within(right, left)


def _plain(path, directory=False):
    for item in (path, *path.parents):
        info = item.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, 'st_file_attributes', 0) & 0x400:
            raise DownloadError('不处理链接或重解析路径：' + str(item))
    info = path.stat()
    if directory:
        if not stat.S_ISDIR(info.st_mode) or path == Path(path.anchor):
            raise DownloadError('安装目录无效或为根目录：' + str(path))
    elif not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        raise DownloadError('不处理特殊文件或共享硬链接：' + str(path))
    return info


def _records(files):
    if not isinstance(files, list) or not files:
        raise DownloadError('缺少安装文件清单，保留旧文件。')
    records = {}
    for record in files:
        if not isinstance(record, dict):
            raise DownloadError('安装文件清单无效。')
        path = _path(record.get('path'))
        size, digest = record.get('bytes'), record.get('sha256')
        if type(size) is not int or size < 0 or not isinstance(digest, str) or not re.fullmatch('[0-9a-fA-F]{64}', digest):
            raise DownloadError('安装清单缺少大小或 SHA-256，保留旧文件。')
        key = _key(path)
        if key in records:
            raise DownloadError('安装清单包含重复路径。')
        records[key] = {'path': str(path), 'bytes': size, 'sha256': digest.lower()}
    return records


def validate_installation(installed):
    """验证新安装清单与唯一配置启动路径，返回独立的可持久化清单。"""
    root = _path(installed.get('directory'))
    _plain(root, directory=True)
    executable = _path(installed.get('executable'))
    records = _records(installed.get('files'))
    if executable.suffix.lower() != '.exe' or _key(executable) not in records:
        raise DownloadError('启动项不在安装文件清单内。')
    for record in records.values():
        path = _path(record['path'])
        if path == root or not _within(path, root):
            raise DownloadError('安装文件超出独立安装目录。')
        info = _plain(path)
        if info.st_size != record['bytes'] or hash_file(path) != record['sha256']:
            raise DownloadError('安装文件发生变化，保留旧文件：' + str(path))
    return {'directory': str(root), 'executable': str(executable), 'files': list(records.values())}


def _task_platform(task):
    install = task.get('install') or {}
    return str((install.get('catalog_game') or {}).get('platform') or install.get('platform') or 'windows').lower()


def _related(task, game):
    install = task.get('install') or {}
    installed = task.get('installed') or {}
    return (install.get('game_id') or installed.get('game_id')) == game.get('id') and _task_platform(task) == _platform(game)


def _ownership(game, tasks):
    if _platform(game) != 'windows' or game.get('local_only'):
        raise DownloadError('仅支持启动器安装的 Windows 游戏；导入游戏保留旧文件。')
    version = str(game.get('installed_version') or '').strip()
    if not version:
        raise DownloadError('已安装版本未知，保留旧文件。')
    root, executable = _path(game.get('install_directory')), _path(game.get('executable'))
    manifest = game.get('installation_manifest') or {}
    matching = []
    for task in tasks:
        installed = task.get('installed') or {}
        if not _related(task, game) or not installed.get('directory') or not installed.get('executable'):
            continue
        if _key(installed['directory']) == _key(root) and _key(installed['executable']) == _key(executable):
            matching.append(task)
    if len(matching) != 1:
        raise DownloadError('找不到唯一的原安装任务，保留旧文件。')
    task = matching[0]
    if task.get('status') != 'complete':
        raise DownloadError('原安装任务尚未完成，保留旧文件。')
    if not task.get('id'):
        raise DownloadError('原安装任务缺少标识。')
    old_version = str((task.get('install') or {}).get('version') or '').strip()
    if old_version != version:
        raise DownloadError('原安装版本与游戏库不一致，保留旧文件。')
    download_root = _path(task.get('directory'))
    installed_root = download_root / 'installed'
    if _key(root) == _key(installed_root) or not _within(root, installed_root):
        raise DownloadError('旧目录不是启动器的独立安装目录，保留旧文件。')
    records = _records(task['installed'].get('files'))
    owned = _records(task.get('owned_files'))
    if any(owned.get(key) != record for key, record in records.items()):
        raise DownloadError('旧文件缺少启动器所有权记录，保留旧文件。')
    if manifest:
        if (manifest.get('task_id') != task['id'] or manifest.get('version') != version
                or _key(manifest.get('directory', '')) != _key(root)
                or _key(manifest.get('executable', '')) != _key(executable)
                or _records(manifest.get('files')) != records):
            raise DownloadError('游戏库安装清单与原任务不一致，保留旧文件。')
    verified = validate_installation(task['installed'])
    return {**verified, 'version': version, 'task_id': task['id'],
            'download_directory': str(download_root)}


def make_update_plan(game, tasks, choice):
    """是/yes/keep 保留；否/no/cleanup 待确认清理；cancel 返回 None。

    game 必须是更新前的游戏库记录；新版本由 install.version 提供。
    将返回值原样放入新任务的 install.update_plan；本函数不修改输入。
    """
    normalized = _CHOICES.get(str(choice).strip().lower())
    if normalized is None:
        raise ValueError('更新选择必须为 yes/keep、no/cleanup 或 cancel。')
    if normalized == 'cancel':
        return None
    for task in tasks:
        if task.get('status') in _ACTIVE and _related(task, game):
            raise DownloadError('此游戏仍有下载或解压任务，请先等待任务结束。')
    plan = {'choice': normalized, 'game_id': game.get('id'), 'platform': _platform(game),
            'game_snapshot': deepcopy(game), 'old_installation': None,
            'cleanup_available': False, 'reason': ''}
    try:
        plan['old_installation'] = _ownership(game, tasks)
        plan['cleanup_available'] = True
    except (DownloadError, OSError, ValueError, TypeError) as exc:
        plan['reason'] = str(exc)
    return plan


def _save_error(store, task, exc):
    cleanup = task.get('old_version_cleanup')
    if cleanup is not None:
        cleanup.update(status='pending', error=str(exc))
        store.save()


def record_update_result(store, task, old_game=None):
    """仅登记保留记录/待办；新安装与游戏库清单必须已先保存。"""
    install = task.get('install') or {}
    plan = install.get('update_plan') or {}
    old = deepcopy(plan.get('game_snapshot') or old_game or {})
    installed = task.get('installed') or {}
    if (not old.get('executable') or not installed.get('directory')
            or _platform(old) != 'windows' or old.get('id') != install.get('game_id')):
        return
    if _key(old.get('install_directory', '')) == _key(installed['directory']):
        return
    game = next((item for item in store.data['library'] if item.get('id') == install.get('game_id')
                 and _platform(item) == 'windows'), None)
    if game is None:
        return
    backup = {'game_id': old.get('id'), 'platform': _platform(old),
              'directory': old.get('install_directory', ''), 'executable': old['executable'],
              'version': str(old.get('installed_version') or ''),
              'task_id': (plan.get('old_installation') or {}).get('task_id', ''),
              'files': deepcopy((plan.get('old_installation') or {}).get('files', [])),
              'choice': plan.get('choice', 'keep'), 'status': 'retained', 'update_task_id': task['id']}
    retained = task.setdefault('retained_versions', [])
    if not any(item.get('directory') == backup['directory'] for item in retained):
        retained.append(deepcopy(backup))
    backups = game.setdefault('backup_versions', [])
    if not any(item.get('directory') == backup['directory'] for item in backups):
        backups.append(deepcopy(backup))
    if (plan.get('choice') == 'cleanup' and plan.get('cleanup_available')
            and plan.get('platform') == 'windows' and plan.get('game_id') == install.get('game_id')
            and old.get('id') == install.get('game_id')
            and compare_versions(install.get('version'), (plan.get('old_installation') or {}).get('version')) == 1):
        task.setdefault('old_version_cleanup', {'status': 'pending', 'progress': 0,
                        'total': len((plan.get('old_installation') or {}).get('files', [])),
                        'completed_files': [], 'backups': [], 'error': ''})
    store.save()


def _cleanup_files(store, task):
    cleanup = task.get('old_version_cleanup')
    plan = (task.get('install') or {}).get('update_plan') or {}
    if not cleanup or plan.get('choice') != 'cleanup' or not plan.get('cleanup_available'):
        return []
    if cleanup.get('status') == 'complete':
        return []
    if task.get('status') != 'complete' or not (task.get('install') or {}).get('enabled'):
        raise DownloadError('新版本尚未成功安装，不提供旧版清理。')
    old = plan.get('old_installation') or {}
    snapshot = plan.get('game_snapshot') or {}
    if plan.get('platform') != 'windows' or plan.get('game_id') != snapshot.get('id') or _platform(snapshot) != 'windows':
        raise DownloadError('更新计划平台或游戏标识不匹配。')
    if (task.get('install') or {}).get('game_id') != plan.get('game_id') or _task_platform(task) != 'windows':
        raise DownloadError('新任务与旧游戏的平台或标识不匹配。')
    if (snapshot.get('local_only') or not snapshot.get('installed_version')
            or snapshot.get('installed_version') != old.get('version')
            or _key(snapshot.get('install_directory', '')) != _key(old.get('directory', ''))
            or _key(snapshot.get('executable', '')) != _key(old.get('executable', ''))):
        raise DownloadError('更新前快照与旧安装清单不一致，保留旧文件。')
    compared = compare_versions((task.get('install') or {}).get('version'), old.get('version'))
    if compared != 1:
        raise DownloadError('不能确认是明确版本升级，保留旧文件。')
    originals = [item for item in store.data['tasks'] if item.get('id') == old.get('task_id')]
    if len(originals) != 1 or originals[0].get('status') != 'complete':
        raise DownloadError('原任务不存在、重复或仍在进行中，保留旧文件。')
    original = originals[0]
    old_root, new_root = _path(old.get('directory')), _path((task.get('installed') or {}).get('directory'))
    _plain(old_root, directory=True)
    _plain(new_root, directory=True)
    if _overlap(old_root, new_root):
        raise DownloadError('新旧安装目录重叠，禁止清理。')
    if (_key(original.get('directory', '')) != _key(old.get('download_directory', ''))
            or _key((original.get('installed') or {}).get('directory', '')) != _key(old_root)
            or _key((original.get('installed') or {}).get('executable', '')) != _key(old.get('executable', ''))
            or not _related(original, snapshot)
            or str((original.get('install') or {}).get('version') or '') != old.get('version')):
        raise DownloadError('原任务安装记录已变化，保留旧文件。')
    installed_parent = _path(old.get('download_directory')) / 'installed'
    if _key(old_root) == _key(installed_parent) or not _within(old_root, installed_parent):
        raise DownloadError('旧安装目录不属于启动器独立输出目录。')
    records = _records(old.get('files'))
    original_records = _records((original.get('installed') or {}).get('files'))
    owned = _records(original.get('owned_files'))
    if records != original_records or any(owned.get(key) != value for key, value in records.items()):
        raise DownloadError('原任务所有权或安装清单已变化，保留旧文件。')
    if _key(old.get('executable', '')) not in records:
        raise DownloadError('旧启动项不在原安装清单内。')
    new_manifest = validate_installation(task.get('installed') or {})
    current = [item for item in store.data['library'] if item.get('id') == plan.get('game_id') and _platform(item) == 'windows']
    if len(current) != 1:
        raise DownloadError('无法确认唯一的新版本游戏库记录。')
    game = current[0]
    manifest = game.get('installation_manifest') or {}
    if (manifest.get('task_id') != task.get('id') or manifest.get('version') != (task.get('install') or {}).get('version')
            or _key(game.get('install_directory', '')) != _key(new_root)
            or _key(game.get('executable', '')) != _key(new_manifest['executable'])
            or game.get('installed_version') != manifest.get('version')
            or _key(manifest.get('directory', '')) != _key(new_root)
            or _key(manifest.get('executable', '')) != _key(new_manifest['executable'])
            or _records(manifest.get('files')) != _records(new_manifest['files'])):
        raise DownloadError('新安装未持久化或启动项已变化，保留旧文件。')
    packages = task.get('extracted_packages') or []
    if len([package for package in packages if package.get('executable')]) != 1:
        raise DownloadError('新安装并非唯一有效启动项，保留旧文件。')
    for other in store.data['library']:
        if other is game:
            continue
        roots = [other.get('install_directory')]
        if other.get('executable'):
            roots.append(str(_path(other['executable']).parent))
        roots.extend(item.get('directory') for item in other.get('backup_versions', []))
        if any(value and _overlap(old_root, _path(value)) for value in roots):
            raise DownloadError('旧目录被其他游戏共享，保留全部文件。')
    for other in store.data['tasks']:
        if other is task:
            continue
        if other.get('status') in _ACTIVE and (_related(other, snapshot)
                or (other.get('directory') and _overlap(old_root, _path(other['directory'])))):
            raise DownloadError('相关任务仍在进行中，禁止清理。')
        if other is original:
            continue
        other_root = (other.get('installed') or {}).get('directory')
        if other_root and _overlap(old_root, _path(other_root)):
            raise DownloadError('旧目录被其他安装任务共享，保留全部文件。')
        if any(_key(item.get('path', '')) in records for item in other.get('owned_files', []) + other.get('created_files', [])):
            raise DownloadError('旧文件被其他任务使用，保留全部文件。')
    completed = cleanup.get('completed_files', [])
    if not isinstance(completed, list) or any(_key(value) not in records for value in completed):
        raise DownloadError('清理进度记录无效。')
    completed_keys = {_key(value) for value in completed}
    files = []
    for key, record in records.items():
        path = _path(record['path'])
        if path == old_root or not _within(path, old_root) or _within(path, new_root):
            raise DownloadError('旧文件路径超出范围，保留全部文件。')
        if key in completed_keys:
            if path.exists() or path.is_symlink():
                raise DownloadError('已回收路径重新出现，禁止再次清理：' + str(path))
            continue
        info = _plain(path)
        if info.st_size != record['bytes'] or hash_file(path) != record['sha256']:
            raise DownloadError('旧文件已修改，保留全部剩余文件：' + str(path))
        files.append(str(path))
    return files


def prepare_cleanup(store, task):
    """返回完整待确认绝对文件路径列表；只校验、保存待办，不备份或回收。

    验证失败抛出 DownloadError，并保存 pending/error，绝不改变更新成功状态。
    """
    try:
        files = _cleanup_files(store, task)
        cleanup = task.get('old_version_cleanup')
        if cleanup and cleanup.get('status') != 'complete':
            cleanup.update(status='pending', progress=len(cleanup.get('completed_files', [])), error='')
            store.save()
        return files
    except (DownloadError, OSError, ValueError, TypeError, KeyError) as exc:
        _save_error(store, task, exc)
        raise DownloadError(str(exc)) from exc


def execute_cleanup(store, task, confirmed=False):
    """仅在用户另行明确确认后分批备份并回收清单文件；每批最多 10 个。

    返回持久化清理状态。任一失败留下 pending/error 和已完成进度，不抛成安装失败。
    """
    if confirmed is not True:
        raise DownloadError('必须先展示完整路径与危险警告，并获得明确确认。')
    from .task_files import backup_and_recycle
    cleanup = task.get('old_version_cleanup')
    if not cleanup:
        raise DownloadError('此更新没有可执行的旧版清理计划。')
    try:
        files = prepare_cleanup(store, task)
        while files:
            batch = files[:10]
            cleanup.update(status='in_progress', error='')
            store.save()
            approved=_records(((task.get('install') or {}).get('update_plan') or {})['old_installation']['files'])
            expected=[approved[_key(path)] for path in batch]
            backup = backup_and_recycle(store.root, batch, expected_records=expected)
            cleanup.setdefault('backups', []).append(str(backup))
            cleanup.setdefault('completed_files', []).extend(batch)
            cleanup.update(progress=len(cleanup['completed_files']), status='pending')
            store.save()
            files = prepare_cleanup(store, task)
        cleanup.update(status='complete', error='')
        for collection in [task.get('retained_versions', [])] + [game.get('backup_versions', []) for game in store.data['library']]:
            for retained in collection:
                if retained.get('update_task_id') == task.get('id') and retained.get('choice') == 'cleanup':
                    retained['status'] = 'recycled'
        store.save()
    except Exception as exc:
        _save_error(store, task, exc)
    return cleanup
