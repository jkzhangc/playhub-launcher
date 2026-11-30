import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from playhub.core import DownloadError,hash_file
from playhub.task_files import backup_and_recycle

class RecycleBaselineTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        self.file=self.root/'old-game.exe';self.file.write_bytes(b'original')
        self.record={'path':str(self.file),'bytes':self.file.stat().st_size,'sha256':hash_file(self.file)}
    def tearDown(self):self.temp.cleanup()
    def test_changed_after_plan_is_never_rebased_to_new_hash(self):
        self.file.write_bytes(b'modified')
        with patch('playhub.task_files.QFile.moveToTrash') as trash:
            with self.assertRaises(DownloadError):backup_and_recycle(self.root,[str(self.file)],[self.record])
            trash.assert_not_called()
        self.assertEqual(self.file.read_bytes(),b'modified')
    def test_change_during_backup_stops_before_recycle(self):
        import shutil
        real_copy=shutil.copy2
        def raced_copy(source,target):
            real_copy(source,target);Path(source).write_bytes(b'modified')
        with patch('playhub.task_files.shutil.copy2',side_effect=raced_copy),patch('playhub.task_files.QFile.moveToTrash') as trash:
            with self.assertRaises(DownloadError):backup_and_recycle(self.root,[str(self.file)],[self.record])
            trash.assert_not_called()
        self.assertTrue(self.file.exists())
    def test_wrong_path_manifest_rejected_before_copy(self):
        record={**self.record,'path':str(self.root/'other.exe')}
        with self.assertRaises(DownloadError):backup_and_recycle(self.root,[str(self.file)],[record])
        self.assertTrue(self.file.exists())

if __name__=='__main__':unittest.main()
