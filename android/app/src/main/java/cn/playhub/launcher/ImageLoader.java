package cn.playhub.launcher;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ImageLoader {
    private static final int MAX_BYTES=8*1024*1024;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKERS=Executors.newFixedThreadPool(2);
    private static final Map<String,List<WeakReference<ImageView>>> PENDING=new HashMap<>();
    private static final LruCache<String,Bitmap> CACHE=new LruCache<String,Bitmap>(12*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return value.getAllocationByteCount();}
    };
    private ImageLoader(){}
    static void load(ImageView view,String url){
        view.setTag(url);
        Bitmap cached=CACHE.get(url);
        if(cached!=null){view.setImageBitmap(cached);return;}
        view.setImageResource(android.R.drawable.ic_menu_gallery);
        synchronized(PENDING){
            List<WeakReference<ImageView>> waiting=PENDING.get(url);
            if(waiting!=null){waiting.add(new WeakReference<>(view));return;}
            waiting=new ArrayList<>();waiting.add(new WeakReference<>(view));PENDING.put(url,waiting);
        }
        WORKERS.execute(()->{
            Bitmap bitmap=null;
            try{bitmap=fetch(url);CACHE.put(url,bitmap);}catch(Exception|OutOfMemoryError ignored){}
            final Bitmap result=bitmap;
            List<WeakReference<ImageView>> waiting;
            synchronized(PENDING){waiting=PENDING.remove(url);}
            MAIN.post(()->{
                if(waiting==null)return;
                for(WeakReference<ImageView> reference:waiting){
                    ImageView target=reference.get();
                    if(target==null||!url.equals(target.getTag()))continue;
                    if(result==null){target.setImageResource(android.R.drawable.ic_menu_report_image);target.setContentDescription(target.getContentDescription()+"，图片加载失败，重新打开可重试");}
                    else target.setImageBitmap(result);
                }
            });
        });
    }
    private static Bitmap fetch(String url)throws IOException{
        HttpURLConnection connection=Net.open(url,java.util.Collections.singletonMap("Accept","image/*"));
        try{
            if(connection.getResponseCode()!=200)throw new Net.HttpError(connection.getResponseCode());
            if(connection.getContentLengthLong()>MAX_BYTES)throw new IOException("图片超过 8 MiB 上限");
            String type=connection.getContentType();
            if(type!=null&&!type.startsWith("image/")&&!type.startsWith("application/octet-stream"))throw new IOException("地址未返回图片");
            byte[] bytes;
            try(InputStream in=connection.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] block=new byte[8192];int count;
                while((count=in.read(block))!=-1){if(out.size()+count>MAX_BYTES)throw new IOException("图片超过 8 MiB 上限");out.write(block,0,count);}
                bytes=out.toByteArray();
            }
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
            if(options.outWidth<=0||options.outHeight<=0||options.outWidth>16000||options.outHeight>16000)throw new IOException("图片格式或尺寸无效");
            options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1440)options.inSampleSize*=2;
            options.inJustDecodeBounds=false;options.inPreferredConfig=Bitmap.Config.RGB_565;
            Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
            if(bitmap==null)throw new IOException("图片解码失败");return bitmap;
        }finally{connection.disconnect();}
    }
}
