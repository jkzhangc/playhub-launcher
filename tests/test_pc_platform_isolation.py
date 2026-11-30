import copy
import json
import os
os.environ.setdefault('QT_QPA_PLATFORM','offscreen')
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from PySide6.QtWidgets import QApplication, QLabel
from playhub.core import StateStore
from playhub.ui import Launcher
from playhub.library_updates import catalog_entry, update_status

APP=QApplication.instance() or QApplication([])

class PcPlatformIsolationTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.store=StateStore(Path(self.temp.name));self.store.data['name']='Test'
        self.pc={'id':'shared','name':'Computer','version':'1.0','source':'https://example.com/pc.zip'}
        self.android={'id':'shared','name':'Phone','platform':'android','version':'8.0','source':'https://example.com/game.apk'}
        with patch.object(Launcher,'load_catalog',Launcher.load_catalog):
            self.window=Launcher(self.store)
    def tearDown(self):
        self.window.manager.close();self.window.cloud.close();self.window.close();APP.processEvents();self.temp.cleanup()
    def test_same_id_cross_platform_never_links_details_or_versions(self):
        self.assertIsNone(catalog_entry(self.pc,[self.android]))
        self.assertFalse(update_status(self.pc,[self.android])['available'])
        self.assertEqual(catalog_entry(self.android,[self.pc,self.android])['name'],'Phone')
    def test_mixed_legacy_cache_filters_store_and_recommendations(self):
        data={'format':'playhub-catalog-v1','games':[self.pc,self.android],
              'merchandising':{'weekly_ids':['phone-only','shared'],'hero':{'game_id':'phone-only'}}}
        data['games'].append({**self.android,'id':'phone-only'})
        path=self.store.root/'catalog-cache.json';path.write_text(json.dumps(data),'utf-8')
        loaded=self.window.load_catalog()
        self.assertEqual([g['name'] for g in loaded],['Computer'])
        self.assertEqual(self.window.catalog_meta['merchandising']['weekly_ids'],['shared'])
        self.assertEqual(self.window.catalog_meta['merchandising']['hero']['game_id'],'')
        self.assertEqual(len(json.loads(path.read_text())['games']),3)
    def test_legacy_phone_library_preserved_but_not_rendered_or_removed(self):
        self.store.data['library']=[copy.deepcopy(self.pc),copy.deepcopy(self.android)]
        self.window.catalog=[self.pc];self.window.show_page('library');APP.processEvents()
        text=' '.join(w.text() for w in self.window.body.findChildren(QLabel))
        self.assertIn('Computer',text);self.assertNotIn('Phone',text)
        self.assertEqual(len(self.store.data['library']),2)
    def test_pc_rejects_phone_game_before_resolving(self):
        with patch.object(self.window,'resolve') as resolve:
            self.window.download_game(self.android)
            resolve.assert_not_called()

if __name__=='__main__':unittest.main()
