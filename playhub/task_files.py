"""Conservative user-confirmed recycling: explicit files, backup first, max 10."""
from datetime import datetime
from pathlib import Path
import json
import shutil
import uuid
from PySide6.QtCore import QFile
from .core import DownloadError,hash_file

def backup_and_recycle(state_root,files,expected_records=None):
    if len(files)>10:raise DownloadError('每次最多处理10个明确文件。')
    def key(value):return str(Path(value)).replace(chr(92),'/').casefold()
    expected=None
    if expected_records is not None:
        expected={key(r['path']):r for r in expected_records}
        if len(expected)!=len(expected_records) or set(expected)!={key(p) for p in files}:
            raise DownloadError('待回收路径与原安装清单不一致。')
    def verify(p,record=None):
        import stat
        for item in (p,*p.parents):
            info=item.lstat()
            if stat.S_ISLNK(info.st_mode) or getattr(info,'st_file_attributes',0)&0x400:
                raise DownloadError('不回收链接或重解析路径：'+str(p))
        info=p.stat()
        if not stat.S_ISREG(info.st_mode) or info.st_nlink!=1:
            raise DownloadError('不是独占的普通文件：'+str(p))
        digest=hash_file(p)
        if record and (info.st_size!=record['size'] or digest!=record['sha256']):
            raise DownloadError('文件已改变，未回收：'+str(p))
        return info,digest
    records=[]
    for value in files:
        p=Path(value)
        original=expected[key(p)] if expected is not None else None
        baseline={'size':original['bytes'],'sha256':original['sha256']} if original else None
        info,digest=verify(p,baseline)
        records.append({'source':str(p),'size':info.st_size,'sha256':digest})
    total=sum(r['size'] for r in records)
    base=Path(state_root)/'recycle-backups';base.mkdir(parents=True,exist_ok=True)
    if shutil.disk_usage(base).free<total+32*1024*1024:raise DownloadError('备份空间不足，未回收任何文件。')
    backup=base/(datetime.now().strftime('%Y%m%d-%H%M%S')+'-'+uuid.uuid4().hex[:6]);backup.mkdir()
    for i,r in enumerate(records):
        target=backup/(str(i+1)+'-'+Path(r['source']).name)
        verify(Path(r['source']),r)
        shutil.copy2(r['source'],target)
        if hash_file(target)!=r['sha256']:raise DownloadError('备份校验失败，未回收文件。')
        verify(Path(r['source']),r)
        r['backup']=str(target)
    (backup/'manifest.json').write_text(json.dumps(records,ensure_ascii=False,indent=2),'utf-8')
    for r in records:
        source=Path(r['source'])
        verify(source,r)
        if hash_file(Path(r['backup']))!=r['sha256']:
            raise DownloadError('备份在回收前发生变化，已停止：'+str(source))
        result=QFile.moveToTrash(str(source))
        ok=result[0] if isinstance(result,tuple) else result
        if not ok or source.exists():raise DownloadError('回收站操作失败，已停止。备份位于：'+str(backup))
    return backup
