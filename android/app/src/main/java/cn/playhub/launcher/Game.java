package cn.playhub.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

public final class Game {
    public final JSONObject raw;
    public final String id, title, packageName, version, description, cover, author, category;
    public final long versionCode;
    public Game(JSONObject data) {
        raw = data;
        id = data.optString("id");
        title = data.optString("title", data.optString("name", "未命名游戏"));
        packageName = data.optString("package_name");
        version = data.optString("version", "未提供");
        versionCode = data.optLong("version_code", -1);
        description = data.optString("description", "暂无介绍");
        cover = data.optString("cover", data.optString("cover_url"));
        author = field("author", field("developer", "未署名"));
        category = data.optString("category", "未分类");
    }
    public List<JSONObject> sources() {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = raw.optJSONArray("sources");
        if (a == null) a = raw.optJSONArray("download_sources");
        if (a != null) for (int i=0;i<a.length();i++) if (a.optJSONObject(i)!=null) out.add(a.optJSONObject(i));
        if (out.isEmpty()) {
            String url = field("download_url", field("source", ""));
            if (!url.trim().isEmpty()) {
                JSONObject s = new JSONObject();
                try {
                    s.put("type", field("download_url", "").isEmpty() ? field("source_type", "direct") : "direct");
                    s.put("url", url);
                } catch (Exception ignored) {}
                out.add(s);
            }
        }
        return out;
    }
    public String field(String key, String fallback) {
        Object value = raw.opt(key);
        if (value == null || value == JSONObject.NULL || value.toString().trim().isEmpty()) return fallback;
        if (value instanceof JSONArray a) { StringBuilder b = new StringBuilder(); for(int i=0;i<a.length();i++) b.append(a.opt(i)).append("\n"); return b.toString(); }
        if (value instanceof JSONObject o) { StringBuilder b = new StringBuilder(); java.util.Iterator<String> keys=o.keys(); while(keys.hasNext()){String k=keys.next(); b.append(k).append("：").append(o.opt(k)).append("\n");} return b.toString(); }
        return value.toString();
    }
}
