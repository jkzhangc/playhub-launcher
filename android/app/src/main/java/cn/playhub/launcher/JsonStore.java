package cn.playhub.launcher;

import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class JsonStore {
    private final AtomicFile file;
    public JsonStore(File target) { file = new AtomicFile(target); }
    public synchronized JSONObject read() throws IOException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile()+".bak").exists()) return new JSONObject();
        try { return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8)); }
        catch (org.json.JSONException e) { throw new IOException("本地数据损坏，已保留原文件，请勿清除应用数据", e); }
    }
    public synchronized void write(JSONObject object) throws IOException {
        FileOutputStream stream = null;
        try { stream = file.startWrite(); stream.write(object.toString().getBytes(StandardCharsets.UTF_8)); file.finishWrite(stream); }
        catch (IOException e) { if(stream != null) file.failWrite(stream); throw e; }
    }
}
