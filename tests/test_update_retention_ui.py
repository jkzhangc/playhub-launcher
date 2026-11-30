import os
os.environ.setdefault('QT_QPA_PLATFORM','offscreen')
import copy
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from PySide6.QtWidgets import QApplication, QMessageBox
from playhub.core import StateStore
from playhub.ui import Launcher
APP=QApplication.instance() or QApplication([])

class UpdateRetentionUiTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        self.store=StateStore(self.root/'state');self.store.data['name']='Test'
        self.exe=self.root/'old.exe';self.exe.write_bytes(b'old')
        self.old={'id':'game','name':'Game','version':'1.0','installed_version':'1.0',
                  'executable':str(self.exe),'install_directory':str(self.root)}
        self.new={'id':'game','name':'Game','version':'2.0','source':'https://example.com/game.zip','auto_install':True,'executable':'game.exe'}
        self.store.data['library']=[copy.deepcopy(self.old)]
        self.window=Launcher(self.store);self.window.catalog=[self.new]
    def tearDown(self):
        self.window.manager.close();self.window.cloud.close();self.window.close();APP.processEvents();self.temp.cleanup()
    def test_cancel_never_resolves_source_or_creates_task(self):
        with patch.object(self.window,'ask_game_update_retention',return_value=None),patch.object(self.window,'resolve') as resolve:
            self.window.download_game(self.new);resolve.assert_not_called()
        self.assertEqual(self.store.data['tasks'],[]);self.assertEqual(self.exe.read_bytes(),b'old')
    def test_yes_carries_immutable_keep_plan(self):
        with patch.object(self.window,'ask_game_update_retention',return_value='keep'),patch.object(self.window,'resolve') as resolve:
            self.window.download_game(self.new)
        plan=resolve.call_args.kwargs['install']['update_plan']
        self.assertEqual(plan['choice'],'keep');self.assertEqual(plan['game_snapshot']['installed_version'],'1.0')
        self.store.data['library'][0]['installed_version']='9.0'
        self.assertEqual(plan['game_snapshot']['installed_version'],'1.0')
        self.assertTrue(self.exe.exists())
    def test_no_does_not_delete_unowned_imported_version(self):
        with patch.object(self.window,'ask_game_update_retention',return_value='cleanup'),patch.object(self.window,'resolve') as resolve,patch.object(QMessageBox,'information') as note:
            self.window.download_game(self.new)
        plan=resolve.call_args.kwargs['install']['update_plan']
        self.assertFalse(plan['cleanup_available']);note.assert_called_once();self.assertTrue(self.exe.exists())
    def test_first_install_does_not_ask_about_old_version(self):
        self.store.data['library']=[]
        with patch.object(self.window,'ask_game_update_retention') as prompt,patch.object(self.window,'resolve') as resolve:
            self.window.download_game(self.new);prompt.assert_not_called()
        self.assertNotIn('update_plan',resolve.call_args.kwargs['install'])
    def test_changed_remote_configuration_does_not_pollute_cache(self):
        captured={}
        self.window.catalog_meta={'games':[self.new]};self.window.catalog=[self.new]
        def defer(fn,done,error=None):captured.update(done=done)
        with patch.object(self.window,'job',side_effect=defer):self.window.refresh_catalog(quiet=True)
        self.store.data['catalog_url']='https://example.com/other.json'
        captured['done']({'games':[]})
        self.assertEqual(self.window.catalog,[self.new]);self.assertFalse((self.store.root/'catalog-cache.json').exists())

if __name__=='__main__':unittest.main()
