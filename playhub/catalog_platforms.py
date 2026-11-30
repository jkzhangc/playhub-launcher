"""固定平台路由，以及兼容旧混合清单的独立平台视图。"""
from copy import deepcopy

PLATFORMS = ('windows', 'android')
CATALOG_PATHS = {'windows': 'catalog/catalog.json', 'android': 'catalog/android.json'}


def normalize_platform(platform=None):
    value = 'windows' if platform is None or platform == '' else str(platform).strip().lower()
    if value not in PLATFORMS:
        raise ValueError('平台仅支持 windows 或 android。')
    return value


def catalog_path(platform=None):
    return CATALOG_PATHS[normalize_platform(platform)]


def empty_catalog(platform=None):
    normalize_platform(platform)
    return {'format': 'playhub-catalog-v1', 'version': 2, 'games': [],
            'merchandising': {'weekly_ids': [], 'hero': {
                'game_id': '', 'title': '发现下一段冒险', 'subtitle': '好游戏，值得被看见。',
                'eyebrow': '本周编辑推荐', 'image': ''}}}


def catalog_for_platform(data, platform=None):
    target = normalize_platform(platform)
    if not isinstance(data, dict) or not isinstance(data.get('games'), list):
        raise ValueError('不是有效商店清单。')
    result = deepcopy(data)
    selected, excluded = [], set()
    for game in result['games']:
        if not isinstance(game, dict):
            raise ValueError('游戏条目必须是对象。')
        raw = game.get('platform')
        try:
            current = normalize_platform(raw)
        except ValueError:
            current = None
        if current == target:
            selected.append(game)
        else:
            excluded.add(game.get('id'))
    result['games'] = selected
    other_only = excluded - {game.get('id') for game in selected}
    merch = result.get('merchandising')
    if isinstance(merch, dict):
        if isinstance(merch.get('weekly_ids'), list):
            merch['weekly_ids'] = [ident for ident in merch['weekly_ids'] if ident not in other_only]
        hero = merch.get('hero')
        if isinstance(hero, dict) and hero.get('game_id') in other_only:
            hero['game_id'] = ''
    return result
