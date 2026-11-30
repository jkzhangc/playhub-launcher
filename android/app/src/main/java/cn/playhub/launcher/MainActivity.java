package cn.playhub.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

public final class MainActivity extends Activity {
    private PlayHubApp app;
    private LinearLayout content, root, navigation, header;
    private ScrollView scroll;
    private ImageView brandMark, refreshIcon;
    private TextView networkTitle,networkSubtitle,networkAction;
    private ImageView networkMark;
    private String page="首页";
    private String query="";
    private String category="全部类别", sort="综合推荐";
    private String renderedPage="";
    private String exportingBackup="";
    private String libraryScope="全部";
    private boolean checkingLauncher,pendingUiRefresh,loadingMirrorNodes;
    private void postUi(Runnable action){app.main.post(new Runnable(){public void run(){if(!isFinishing()&&!isDestroyed())action.run();}});}
    private static final String[] LIBRARY_SCOPES={"全部","有更新","已安装","下载中","已收藏"};
    private static final String[] SORTS={"综合推荐","名称排序","开发者排序"};
    private final Runnable cloudTick=new Runnable(){public void run(){if(page.equals("下载"))syncCloud();app.main.postDelayed(this,1500);}};
    private final Runnable listener=()->{if(getCurrentFocus() instanceof EditText&&!page.equals("下载")){pendingUiRefresh=true;renderNavigation();updateNetworkViews();return;}render();};
    private final java.util.concurrent.atomic.AtomicBoolean syncingCloud=new java.util.concurrent.atomic.AtomicBoolean();
        @Override public void onCreate(Bundle saved){
        super.onCreate(saved);app=(PlayHubApp)getApplication();
        if(saved!=null){page=saved.getString("page","首页");query=saved.getString("query","");category=saved.getString("category","全部类别");sort=saved.getString("sort",SORTS[0]);exportingBackup=saved.getString("exporting_backup","");libraryScope=saved.getString("library_scope","全部");}
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFocusableInTouchMode(true);
        header=new LinearLayout(this);header.setGravity(android.view.Gravity.CENTER_VERTICAL);header.setPadding(dp(20),dp(10),dp(12),dp(10));root.addView(header,new LinearLayout.LayoutParams(-1,-2));
        brandMark=icon("brand",accent(),28);header.addView(brandMark,new LinearLayout.LayoutParams(dp(28),dp(28)));
        TextView title=new TextView(this);title.setText("PlayHub");title.setTextSize(21);title.setTextColor(0xff1d2940);title.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));
        LinearLayout.LayoutParams brand=new LinearLayout.LayoutParams(-2,-2);brand.setMargins(dp(9),0,dp(9),0);header.addView(title,brand);
        TextView platform=new TextView(this);platform.setText("ANDROID");platform.setTextSize(9);platform.setLetterSpacing(0.08f);platform.setTextColor(0xff6d7890);platform.setPadding(dp(7),dp(4),dp(7),dp(4));platform.setBackground(rounded(0xffedf0f6,false));header.addView(platform);if(getResources().getConfiguration().screenWidthDp<360||getResources().getConfiguration().fontScale>1.15f)platform.setVisibility(View.GONE);
        View space=new View(this);header.addView(space,new LinearLayout.LayoutParams(0,1,1));
        refreshIcon=icon("refresh",accent(),22);refreshIcon.setPadding(dp(12),dp(12),dp(12),dp(12));refreshIcon.setBackground(ripple(tint(),0,16));refreshIcon.setContentDescription("刷新安卓商店");header.addView(refreshIcon,new LinearLayout.LayoutParams(dp(48),dp(48)));refreshIcon.setOnClickListener(v->app.refresh());
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        content=new LinearLayout(this);content.setOrientation(1);content.setPadding(dp(20),0,dp(20),dp(20));scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        navigation=new LinearLayout(this);navigation.setGravity(android.view.Gravity.CENTER_VERTICAL);navigation.setPadding(dp(10),dp(6),dp(10),dp(6));root.addView(navigation,new LinearLayout.LayoutParams(-1,-2));setContentView(root);
        applySystemInsets();render();
    }
    @Override protected void onResume(){super.onResume();app.listeners.add(listener);app.visible(true);syncCloud();render();app.main.removeCallbacks(cloudTick);app.main.postDelayed(cloudTick,1500);}
    @Override protected void onPause(){app.main.removeCallbacks(cloudTick);app.listeners.remove(listener);app.visible(false);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle state){state.putString("page",page);state.putString("query",query);state.putString("category",category);state.putString("sort",sort);state.putString("exporting_backup",exportingBackup);state.putString("library_scope",libraryScope);super.onSaveInstanceState(state);}
    private void applySystemInsets(){
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.WHITE);
        if(Build.VERSION.SDK_INT>=29){getWindow().setStatusBarContrastEnforced(false);getWindow().setNavigationBarContrastEnforced(false);}
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController controller=getWindow().getInsetsController();
            if(controller!=null)controller.setSystemBarsAppearance(android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            root.setOnApplyWindowInsetsListener((view,insets)->{android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());int bottom=Math.max(bars.bottom,insets.getInsets(android.view.WindowInsets.Type.ime()).bottom);root.setPadding(bars.left,bars.top,bars.right,bottom);return android.view.WindowInsets.CONSUMED;});
        }else{
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            root.setOnApplyWindowInsetsListener((view,insets)->{root.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets.consumeSystemWindowInsets();});
        }
        root.requestApplyInsets();
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(LinearLayout parent,String value,int size){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(size>=18?0xff1e2b42:0xff627189);t.setIncludeFontPadding(false);t.setLineSpacing(dp(3),1f);t.setPadding(0,dp(5),0,dp(5));
        if(size>=18)t.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));parent.addView(t);return t;
    }
    private int accent(){return app.settings().optString("theme","blue").equals("green")?0xff16835d:0xff2563eb;}
    private int tint(){return accent()==0xff16835d?0xffe7f5ed:0xffeaf1ff;}
    private android.graphics.drawable.GradientDrawable rounded(int color,boolean highlighted){
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();d.setColor(color);d.setCornerRadius(dp(20));
        if(highlighted)d.setStroke(dp(1),0xffef8b96);return d;
    }
    private android.graphics.drawable.Drawable ripple(int color,int border,int radius){
        android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));if(border!=0)shape.setStroke(dp(1),border);
        return new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x182563eb),shape,null);
    }
    private Button button(LinearLayout parent,String label,Runnable action){
        Button b=new Button(this);b.setText(label);b.setTextSize(13);b.setTextColor(accent());b.setAllCaps(false);b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setPadding(dp(10),dp(9),dp(10),dp(9));b.setGravity(android.view.Gravity.CENTER);b.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));
        b.setBackgroundTintList(null);b.setBackground(ripple(tint(),0,12));b.setStateListAnimator(null);
        LinearLayout.LayoutParams params=parent.getOrientation()==LinearLayout.HORIZONTAL?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2);params.setMargins(dp(3),dp(5),dp(3),dp(5));parent.addView(b,params);
        b.setOnClickListener(v->{try{action.run();}catch(Exception e){Installer.notice(this,e.getMessage());}});return b;
    }
    private Button primary(LinearLayout parent,String label,Runnable action){Button b=button(parent,label,action);b.setTextColor(Color.WHITE);b.setBackground(ripple(accent(),0,12));return b;}
    private LinearLayout card(){
        LinearLayout c=new LinearLayout(this);c.setOrientation(1);c.setPadding(dp(16),dp(14),dp(16),dp(14));c.setBackground(ripple(Color.WHITE,0xffe8edf3,20));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(8),0,dp(8));content.addView(c,p);return c;
    }
    private ImageView icon(String kind,int color,int size){ImageView image=new ImageView(this);image.setImageDrawable(new LineIcon(kind,color));image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);image.setMinimumWidth(dp(size));image.setMinimumHeight(dp(size));return image;}
    private final class LineIcon extends android.graphics.drawable.Drawable{
        private final String kind;private final android.graphics.Paint paint=new android.graphics.Paint(3);private final int color;
        LineIcon(String kind,int color){this.kind=kind;this.color=color;}
        private void line(android.graphics.Canvas c,float... xy){android.graphics.Path p=new android.graphics.Path();p.moveTo(xy[0],xy[1]);for(int i=2;i<xy.length;i+=2)p.lineTo(xy[i],xy[i+1]);c.drawPath(p,paint);}
        @Override public void draw(android.graphics.Canvas c){c.save();android.graphics.Rect b=getBounds();c.translate(b.left,b.top);c.scale(b.width()/24f,b.height()/24f);paint.setColor(color);paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setStrokeWidth(1.7f);paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            switch(kind){
                case "brand"->{paint.setStyle(android.graphics.Paint.Style.FILL);c.drawRoundRect(0,0,24,24,7,7,paint);paint.setColor(Color.WHITE);android.graphics.Path p=new android.graphics.Path();p.moveTo(9,6.8f);p.lineTo(17,12);p.lineTo(9,17.2f);p.close();c.drawPath(p,paint);}
                case "首页"->{line(c,3,10,12,3,21,10);line(c,5,9,5,21,10,21,10,15,14,15,14,21,19,21,19,9);}
                case "商店"->{line(c,3,9,5,3,19,3,21,9);line(c,5,13,5,21,19,21,19,13);c.drawRoundRect(3,9,21,13,2,2,paint);line(c,10,21,10,16,14,16,14,21);}
                case "游戏库"->{c.drawRoundRect(3,4,10,20,2,2,paint);c.drawRoundRect(13,4,20,20,2,2,paint);line(c,6,8,7,8);line(c,16,8,17,8);}
                case "下载"->{line(c,12,3,12,15);line(c,7,10,12,15,17,10);line(c,4,16,4,21,20,21,20,16);}
                case "设置"->{c.drawCircle(12,12,3,paint);c.drawCircle(12,12,8,paint);for(int i=0;i<6;i++){c.save();c.rotate(i*60,12,12);line(c,12,2,12,4);c.restore();}}
                case "refresh"->{c.drawArc(4,4,20,20,40,290,false,paint);line(c,20,3,20,9,14,9);}
                case "cloud"->{c.drawArc(2,10,12,20,90,180,false,paint);c.drawArc(7,5,20,18,180,195,false,paint);c.drawArc(15,10,23,20,270,180,false,paint);line(c,7,20,18,20);}
                case "search"->{c.drawCircle(10,10,6,paint);line(c,15,15,21,21);}
                case "controller"->{c.drawRoundRect(2,6,22,19,5,5,paint);line(c,6,12,12,12);line(c,9,9,9,15);c.drawCircle(17,10,0.7f,paint);c.drawCircle(19,14,0.7f,paint);}
                default->{c.drawCircle(12,12,9,paint);line(c,12,7,12,13);c.drawPoint(12,17,paint);}
            }c.restore();
        }
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
        @Override public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
    private int updates(){
        int count=0;Iterator<String> ids=app.library().keys();
        while(ids.hasNext()){JSONObject local=app.library().optJSONObject(ids.next());if(local!=null&&local.optBoolean("update"))count++;}return count;
    }
    private void navigate(String next){
        View focus=getCurrentFocus();if(page.equals("商店")&&focus instanceof EditText)query=((EditText)focus).getText().toString().trim();if(focus!=null){((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(),0);focus.clearFocus();}
        page=next;render();
    }
    private void renderNavigation(){
        navigation.removeAllViews();navigation.setBackground(ripple(Color.WHITE,0xffe9edf3,0));String[] pages={"首页","商店","游戏库","下载","设置"};int count=updates();
        for(String name:pages){
            boolean selected=page.equals(name);int color=selected?accent():0xff8b96a7;
            LinearLayout item=new LinearLayout(this);item.setOrientation(1);item.setGravity(android.view.Gravity.CENTER);item.setPadding(0,dp(4),0,dp(4));item.setBackground(ripple(Color.WHITE,0,14));navigation.addView(item,new LinearLayout.LayoutParams(0,-2,1));
            android.widget.FrameLayout mark=new android.widget.FrameLayout(this);mark.setBackground(rounded(selected?tint():Color.TRANSPARENT,false));item.addView(mark,new LinearLayout.LayoutParams(dp(50),dp(30)));
            android.widget.FrameLayout.LayoutParams ip=new android.widget.FrameLayout.LayoutParams(dp(22),dp(22),android.view.Gravity.CENTER);mark.addView(icon(name,color,22),ip);
            if(name.equals("游戏库")&&count>0){TextView badge=new TextView(this);badge.setText(count>99?"99+":String.valueOf(count));badge.setTextSize(8);badge.setTextColor(Color.WHITE);badge.setGravity(android.view.Gravity.CENTER);badge.setBackground(rounded(0xffe34358,false));android.widget.FrameLayout.LayoutParams bp=new android.widget.FrameLayout.LayoutParams(dp(count>9?22:15),dp(15),android.view.Gravity.RIGHT|android.view.Gravity.TOP);mark.addView(badge,bp);}
            TextView label=new TextView(this);label.setText(name);label.setTextSize(11);label.setIncludeFontPadding(false);label.setPadding(0,dp(5),0,0);label.setTextColor(selected?accent():0xff63718a);label.setTypeface(null,selected?1:0);item.addView(label);
            item.setContentDescription(name+(name.equals("游戏库")&&count>0?"，"+count+" 个更新":""));item.setOnClickListener(v->{if(!page.equals(name))navigate(name);});
        }
    }
    private void render(){
        if(isFinishing()||isDestroyed()||content==null)return;pendingUiRefresh=false;boolean transition=!page.equals(renderedPage);int oldY=transition?0:scroll.getScrollY();
        root.setBackgroundColor(accent()==0xff16835d?0xfff5f9f6:0xfff5f7fb);header.setBackgroundColor(accent()==0xff16835d?0xfff5f9f6:0xfff5f7fb);
        brandMark.setImageDrawable(new LineIcon("brand",accent()));refreshIcon.setImageDrawable(new LineIcon("refresh",accent()));refreshIcon.setBackground(ripple(tint(),0,16));refreshIcon.setContentDescription(app.isRefreshing()?"正在连接安卓商店":"刷新安卓商店");
        renderNavigation();content.animate().cancel();content.setAlpha(1);content.setTranslationY(0);content.removeAllViews();networkTitle=null;networkSubtitle=null;networkAction=null;networkMark=null;
        if(!app.error.trim().isEmpty()){LinearLayout notice=card();text(notice,"本地操作提示",15).setTextColor(0xffb46135);text(notice,app.error,13);button(notice,"查看设置",()->{page="设置";render();});}
        switch(page){case "首页"->home();case "游戏库"->library();case "下载"->downloads();case "设置"->settings();default->store();}
        renderedPage=page;scroll.post(()->scroll.scrollTo(0,oldY));
        if(transition&&app.settings().optBoolean("animations",true)){content.setAlpha(0);content.setTranslationY(dp(12));content.animate().alpha(1).translationY(0).setDuration(220).start();}
    }
    private void home(){
        text(content,"为热爱，随时开玩",12).setTextColor(accent());
        LinearLayout heroPanel=card();heroPanel.setPadding(dp(20),dp(20),dp(20),dp(18));
        android.graphics.drawable.GradientDrawable gradient=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,accent()==0xff16835d?new int[]{0xffe5f4eb,0xfff1f8ec}:new int[]{0xffe4eeff,0xffeff1fe});gradient.setCornerRadius(dp(24));heroPanel.setBackground(gradient);
        LinearLayout eyebrow=new LinearLayout(this);eyebrow.setGravity(android.view.Gravity.CENTER_VERTICAL);heroPanel.addView(eyebrow);
        TextView edition=text(eyebrow,"PLAYHUB  /  DISCOVER",10);edition.setLetterSpacing(0.12f);edition.setTextColor(accent());View gap=new View(this);eyebrow.addView(gap,new LinearLayout.LayoutParams(0,1,1));eyebrow.addView(icon("controller",accent(),30),new LinearLayout.LayoutParams(dp(30),dp(30)));
        TextView heading=text(heroPanel,"好游戏，\n就在下一次发现。",28);heading.setLineSpacing(dp(2),1f);heading.setPadding(0,dp(13),0,dp(11));
        text(heroPanel,"发现独立作品，把喜欢的游戏\n装进你的口袋。",14).setTextColor(0xff637491);
        primary(heroPanel,"探索安卓商店  →",()->{page="商店";render();});
        connectionCard();
        if(updates()>0){LinearLayout updated=card();text(updated,"游戏库有 "+updates()+" 个新版本",17).setTextColor(0xffd34356);text(updated,"喜欢的游戏又有新内容了",13);button(updated,"查看游戏更新",()->{page="游戏库";libraryScope="有更新";render();});}
        Game featured=app.catalog.find(app.catalog.hero.optString("game_id"));
        if(featured!=null){text(content,app.catalog.hero.optString("title","编辑推荐"),20);gameCard(featured);String subtitle=app.catalog.hero.optString("subtitle");if(!subtitle.trim().isEmpty())text(content,subtitle,14);}
        if(!app.catalog.weekly.isEmpty()){text(content,"本周精选",20);for(String id:app.catalog.weekly){Game game=app.catalog.find(id);if(game!=null&&!game.equals(featured))gameCard(game);}}
        if(featured==null&&app.catalog.weekly.isEmpty()){
            text(content,"发现游戏",20);
            if(app.catalog.games.isEmpty())catalogEmpty();
            else for(int i=0;i<Math.min(4,app.catalog.games.size());i++)gameCard(app.catalog.games.get(i));
        }
        if(app.library().length()>0){LinearLayout shelf=card();text(shelf,"你的游戏，随时回来",17);text(shelf,app.library().length()+" 款游戏已加入游戏库，离线时也可以查看。",13);button(shelf,"打开游戏库",()->{page="游戏库";render();});}
    }
    private String routeName(){return "api".equals(app.catalogRoute)?"GitHub 官方 API":"raw".equals(app.catalogRoute)?"GitHub 原始文件":"尚未连接";}
    private void connectionCard(){
        LinearLayout c=card();c.setPadding(dp(14),dp(10),dp(14),dp(10));LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);c.addView(row);
        networkMark=icon("cloud",accent(),22);row.addView(networkMark,new LinearLayout.LayoutParams(dp(22),dp(22)));
        LinearLayout labels=new LinearLayout(this);labels.setOrientation(1);labels.setPadding(dp(11),0,dp(6),0);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        networkTitle=text(labels,"",13);networkTitle.setTextColor(0xff3e4d64);networkSubtitle=text(labels,"",11);
        networkAction=new TextView(this);networkAction.setTextColor(accent());networkAction.setTextSize(12);networkAction.setMinHeight(dp(48));networkAction.setGravity(android.view.Gravity.CENTER);networkAction.setPadding(dp(8),dp(8),dp(4),dp(8));row.addView(networkAction);
        networkAction.setOnClickListener(v->{if("online".equals(app.catalogState))showNetworkStatus();else app.refresh();});c.setOnClickListener(v->showNetworkStatus());updateNetworkViews();
    }
    private void updateNetworkViews(){
        if(networkTitle==null)return;boolean busy=app.isRefreshing(),online="online".equals(app.catalogState),cached=app.state.optJSONObject("catalog_cache")!=null;
        networkTitle.setText(busy?"正在连接安卓商店":online?"商店已连接":"missing".equals(app.catalogState)?"商店清单暂不可用":cached?"当前使用离线内容":"暂时无法连接商店");
        networkSubtitle.setText(busy?"会在官方地址之间自动切换":online?routeName()+" · "+app.catalog.games.size()+" 款游戏":cached?"保留上次内容，游戏和备份不受影响":"稍后重试，或到设置切换官方线路");
        networkAction.setText(busy?"连接中":online?"详情  ›":"重试  ↻");networkMark.setImageDrawable(new LineIcon(busy?"refresh":"cloud",busy?accent():online?0xff16835d:0xffb77928));
    }
    private void showNetworkStatus(){
        long checked=app.state.optLong("catalog_checked_at",0);String stamp=checked>0?android.text.format.DateFormat.format("MM-dd HH:mm",checked).toString():"尚无成功记录";
        new AlertDialog.Builder(this).setTitle("商店连接状态").setMessage("最近成功："+stamp+"\n线路："+routeName()+"\n\n"+app.catalogDetail+"\n\n仅尝试同仓库 GitHub 官方地址；不使用第三方代理。若两条线路均不可达，需要切换 Wi-Fi / 移动网络后重试。失败不会清空游戏库或旧版备份。")
            .setPositiveButton("重新连接",(dialog,index)->app.refresh()).setNeutralButton("连接设置",(dialog,index)->{page="设置";render();}).setNegativeButton("关闭",null).show();
    }
    private void emptyState(String symbol,String title,String description,String action,Runnable onClick){
        LinearLayout c=card();c.setGravity(android.view.Gravity.CENTER_HORIZONTAL);c.setPadding(dp(20),dp(25),dp(20),dp(22));ImageView image=icon(symbol,accent(),42);image.setPadding(dp(10),dp(10),dp(10),dp(10));image.setBackground(rounded(tint(),false));c.addView(image,new LinearLayout.LayoutParams(dp(62),dp(62)));
        TextView heading=text(c,title,17);heading.setGravity(android.view.Gravity.CENTER);heading.setPadding(0,dp(18),0,dp(5));TextView body=text(c,description,13);body.setGravity(android.view.Gravity.CENTER);body.setPadding(0,dp(3),0,dp(13));if(action!=null)button(c,action,onClick);
    }
    private void catalogEmpty(){
        String state=app.catalogState;
        if(app.isRefreshing())emptyState("search","正在寻找好游戏","正在尝试官方商店线路，请稍候。",null,null);
        else if("online".equals(state))emptyState("controller","新作品正在路上","安卓商店暂时还没有上架游戏。\n也可以先导入自己的 APK。","去游戏库导入",()->{page="游戏库";render();});
        else if(app.state.optJSONObject("catalog_cache")!=null)emptyState("cloud","离线内容暂时为空","上次保存的商店中尚无游戏。\n本次连接尚未成功，不代表最新上架情况。","重新连接",app::refresh);
        else emptyState("cloud","好游戏，稍等一下","暂未获取到商店内容。\n连接失败不代表商店没有游戏。","连接设置",()->{page="设置";render();});
    }
    private void store(){
        text(content,"发现你的下一款游戏",23);text(content,"独立作品 · 安卓专属",12);connectionCard();
        LinearLayout search=card();search.setOrientation(LinearLayout.HORIZONTAL);search.setGravity(android.view.Gravity.CENTER_VERTICAL);search.setPadding(dp(12),dp(3),dp(6),dp(3));search.addView(icon("search",0xff8a98ae,20),new LinearLayout.LayoutParams(dp(20),dp(20)));EditText input=new EditText(this);
        input.setSingleLine(true);input.setTextSize(14);input.setTextColor(0xff29374c);input.setHintTextColor(0xff8794a8);input.setHint("搜索游戏、作者或分类");input.setText(query);input.setBackgroundColor(Color.TRANSPARENT);input.setPadding(dp(10),dp(10),dp(6),dp(10));input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);input.setMinHeight(dp(48));search.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        input.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){query=s.toString();}public void afterTextChanged(android.text.Editable e){}});
        input.setOnFocusChangeListener((view,focused)->{if(!focused&&pendingUiRefresh)postUi(()->{if(pendingUiRefresh)render();});});
        TextView searchAction=new TextView(this);searchAction.setText("搜索");searchAction.setTextSize(13);searchAction.setTextColor(accent());searchAction.setPadding(dp(10),dp(14),dp(10),dp(14));search.addView(searchAction);Runnable perform=()->{query=input.getText().toString().trim();((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(),0);render();};searchAction.setOnClickListener(v->perform.run());input.setOnEditorActionListener((v,action,event)->{if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){perform.run();return true;}return false;});
        TreeSet<String> categories=new TreeSet<>();for(Game g:app.catalog.games)categories.add(g.category);
        List<String> choices=new ArrayList<>();choices.add("全部类别");choices.addAll(categories);LinearLayout filters=new LinearLayout(this);content.addView(filters);
        button(filters,"类别："+category,()->new AlertDialog.Builder(this).setTitle("类别筛选").setSingleChoiceItems(choices.toArray(new String[0]),choices.indexOf(category),(d,w)->{query=input.getText().toString().trim();category=choices.get(w);d.dismiss();render();}).setNegativeButton("取消",null).show());
        button(filters,sort,()->new AlertDialog.Builder(this).setTitle("排序方式").setSingleChoiceItems(SORTS,Arrays.asList(SORTS).indexOf(sort),(d,w)->{query=input.getText().toString().trim();sort=SORTS[w];d.dismiss();render();}).setNegativeButton("取消",null).show());
        List<Game> games=new ArrayList<>();
        for(Game g:app.catalog.games){String hay=(g.title+" "+g.author+" "+g.category).toLowerCase(Locale.ROOT);if(hay.contains(query.toLowerCase(Locale.ROOT))&&(category.equals("全部类别")||category.equals(g.category)))games.add(g);}
        switch(sort){
            case "名称排序"->games.sort(Comparator.comparing(g->g.title,String.CASE_INSENSITIVE_ORDER));
            case "开发者排序"->games.sort(Comparator.comparing(g->g.author,String.CASE_INSENSITIVE_ORDER));
            default->games.sort(Comparator.comparingInt(g->{int position=app.catalog.weekly.indexOf(g.id);return position<0?app.catalog.weekly.size():position;}));
        }
        text(content,"共 "+games.size()+" 款安卓游戏",14);for(Game g:games)gameCard(g);
        if(games.isEmpty()){if(app.catalog.games.isEmpty())catalogEmpty();else emptyState("search","暂时没有找到","试试其他名称，或切回全部类别。","清除筛选",()->{query="";category="全部类别";render();});}
    }
    private void cover(LinearLayout parent,Game game){
        if(game.cover.trim().isEmpty()){LinearLayout placeholder=new LinearLayout(this);placeholder.setGravity(android.view.Gravity.CENTER);placeholder.setBackground(rounded(tint(),false));placeholder.addView(icon("controller",accent(),42),new LinearLayout.LayoutParams(dp(42),dp(42)));LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(112));params.setMargins(0,0,0,dp(8));parent.addView(placeholder,params);}
        else image(parent,game.cover,"《"+game.title+"》封面",170);
    }
    private void image(LinearLayout parent,String url,String label,int height){
        if(url.trim().isEmpty())return;ImageView view=new ImageView(this);view.setScaleType(label.contains("截图")?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);view.setContentDescription(label);
        view.setBackground(rounded(tint(),false));view.setClipToOutline(true);parent.addView(view,new LinearLayout.LayoutParams(-1,dp(height)));ImageLoader.load(view,url);
    }
    private void gameCard(Game game){
        LinearLayout c=card();cover(c,game);text(c,game.title,19).setTypeface(null,1);text(c,game.author+" · "+game.category+" · "+game.version,13);
        TextView description=text(c,game.description,14);description.setMaxLines(3);description.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.setOnClickListener(v->details(game));LinearLayout action=new LinearLayout(this);action.setGravity(android.view.Gravity.CENTER_VERTICAL);c.addView(action);TextView kind=text(action,"ANDROID  ·  "+game.category,10);kind.setTextColor(accent());View gap=new View(this);action.addView(gap,new LinearLayout.LayoutParams(0,1,1));TextView more=text(action,"查看详情  ›",13);more.setTextColor(accent());more.setPadding(dp(10),dp(12),0,dp(8));more.setOnClickListener(v->details(game));
    }
    private void details(Game game){
        LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(16),dp(4),dp(16),dp(4));ScrollView sc=new ScrollView(this);sc.addView(box);
        cover(box,game);text(box,game.description,15);text(box,"版本："+game.version+"（"+game.versionCode+"）\n包名："+(game.packageName.trim().isEmpty()?"未提供，不能安装":game.packageName)+"\n作者："+game.author,13);
        text(box,"作者的话",19).setTypeface(null,1);text(box,game.field("author_notes","作者暂未留言"),15).setTextIsSelectable(true);
        JSONArray screenshots=game.raw.optJSONArray("screenshots");
        if(screenshots!=null&&screenshots.length()>0){text(box,"游戏截图",19);for(int i=0;i<screenshots.length();i++){Object item=screenshots.opt(i);String url=item instanceof JSONObject?((JSONObject)item).optString("url",((JSONObject)item).optString("src")):screenshots.optString(i);image(box,url,game.title+" 截图 "+(i+1),220);}}
        for(String[] field:new String[][]{{"更新日志","changelog"},{"系统需求","system_requirements"},{"操作说明","controls"},{"许可证","license"}})text(box,field[0]+"\n"+game.field(field[1],"未提供"),14);
        JSONObject local=app.local(game);
        Button favoriteButton=button(box,local!=null&&local.optBoolean("favorite")?"取消收藏":"收藏到游戏库",()->{});
        favoriteButton.setOnClickListener(v->{try{JSONObject current=app.local(game);boolean favorite=current!=null&&current.optBoolean("favorite");app.remember(game,!favorite);favoriteButton.setText(favorite?"收藏到游戏库":"取消收藏");}catch(Exception e){Installer.notice(this,e.getMessage());}});
        if(local!=null&&local.optBoolean("update"))text(box,"可更新："+local.optString("installed_version","未知")+" → "+game.version,15).setTextColor(accent());
        button(box,"选择下载来源",()->sources(game));if(PackageChecks.installed(app,game.packageName)!=null)button(box,"启动已安装游戏",()->launch(game));
        new AlertDialog.Builder(this).setTitle(game.title).setView(sc).setNegativeButton("关闭",null).show();
    }
    private void sources(Game game){List<JSONObject> sources=game.sources();if(sources.isEmpty()){Installer.notice(this,"未配置安卓下载来源");return;}String[] labels=new String[sources.size()];for(int i=0;i<labels.length;i++){JSONObject s=sources.get(i);labels[i]=SourceResolver.label(s,SourceResolver.kind(s))+" · "+SourceResolver.kind(s);}new AlertDialog.Builder(this).setTitle("选择官方来源").setItems(labels,(d,w)->Installer.downloadConsent(this,app,game,keep->resolve(game,sources.get(w),keep))).setNegativeButton("取消",null).show();}
    private void resolve(Game game,JSONObject source,boolean keep){app.io.execute(()->{try{List<SourceResolver.Choice> choices=SourceResolver.resolve(source);postUi(()->{if(isFinishing())return;String[] names=new String[choices.size()];for(int i=0;i<names.length;i++)names[i]=choices.get(i).name();new AlertDialog.Builder(this).setTitle("选择实际文件").setItems(names,(d,w)->queue(game,choices.get(w),keep)).setNegativeButton("取消",null).show();});}catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});}
    private void queue(Game game,SourceResolver.Choice choice,boolean keep){try{
        if(choice.kind().equals("cloud")){if(game!=null)synchronized(app){JSONObject local=app.local(game);app.remember(game,local!=null&&local.optBoolean("favorite"));}page="下载";startActivity(new Intent(this,CloudActivity.class).putExtra("url",choice.url()).putExtra("game_id",game==null?"":game.id).putExtra("keep",keep).putExtra("sha256",choice.sha256()).putExtra("expected_size",choice.size()));return;}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},7);
        JSONObject job=new JSONObject();String id=UUID.randomUUID().toString();job.put("id",id);job.put("game_id",game==null?"":game.id);job.put("name",choice.name());job.put("url",choice.url());job.put("expected_size",choice.size());job.put("sha256",choice.sha256());job.put("kind",choice.kind());job.put("keep",keep);job.put("status","已暂停");synchronized(app){if(game!=null){JSONObject local=app.local(game);app.remember(game,local!=null&&local.optBoolean("favorite"));}app.jobs().put(job);app.save();}DownloadService.command(this,id,"start");page="下载";render();
    }catch(Exception e){Installer.notice(this,e.getMessage());}}
    private void newDownload(){
        LinearLayout form=new LinearLayout(this);form.setOrientation(1);form.setPadding(dp(20),0,dp(20),0);
        text(form,"粘贴你有权访问的 HTTPS 直链、公开 Release、网盘分享或磁力链接。下载不会自动执行；未关联商店的 APK 需导入并由系统确认。",14);
        EditText address=new EditText(this);address.setHint("https://… 或 magnet:?…");address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);form.addView(address);
        EditText hash=new EditText(this);hash.setSingleLine(true);hash.setHint("SHA-256（可选，64 位十六进制）");form.addView(hash);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("新建下载").setView(form).setPositiveButton("解析来源",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{
            String url=address.getText().toString().trim(),digest=hash.getText().toString().trim();
            if(!url.startsWith("magnet:"))Policies.https(url);
            if(!digest.isEmpty()&&!digest.matches("[0-9a-fA-F]{64}"))throw new IOException("SHA-256 必须是 64 位十六进制");
            JSONObject source=new JSONObject().put("type","auto").put("url",url).put("sha256",digest);
            dialog.dismiss();resolve(null,source,true);
        }catch(Exception e){Installer.notice(this,e.getMessage());}}));dialog.show();
    }
    private Game remembered(String id){Game g=app.catalog.find(id);if(g!=null)return g;JSONObject local=app.library().optJSONObject(id);return local!=null&&local.optJSONObject("game")!=null?new Game(local.optJSONObject("game")):null;}
    private boolean downloading(String gameId){JSONArray jobs=app.jobs();for(int i=0;i<jobs.length();i++){JSONObject job=jobs.optJSONObject(i);if(job!=null&&gameId.equals(job.optString("game_id"))&&Policies.activeDownload(job.optString("status")))return true;}return false;}
    private void library(){
        text(content,"游戏库"+(updates()>0?" · "+updates()+" 个更新":""),22);
        button(content,"筛选："+libraryScope,()->new AlertDialog.Builder(this).setTitle("游戏库筛选").setSingleChoiceItems(LIBRARY_SCOPES,Arrays.asList(LIBRARY_SCOPES).indexOf(libraryScope),(dialog,index)->{libraryScope=LIBRARY_SCOPES[index];dialog.dismiss();render();}).setNegativeButton("取消",null).show());
        button(content,"导入本地 APK",()->{Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/vnd.android.package-archive").addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(pick,71);});
        JSONArray names=app.library().names();
        if(names==null||names.length()==0){emptyState("游戏库","喜欢的游戏，收进这里","收藏、下载的作品会出现在这里。\n也可以导入你自己的完整 APK。","去发现游戏",()->{page="商店";render();});return;}
        List<Game> games=new ArrayList<>();for(int i=0;i<names.length();i++){Game game=remembered(names.optString(i));if(game!=null)games.add(game);}
        games.sort(Comparator.comparing((Game g)->{JSONObject l=app.local(g);return l!=null&&l.optBoolean("update")?0:1;}).thenComparing(g->g.title,String.CASE_INSENSITIVE_ORDER));
        int visible=0;
        for(Game g:games){
            JSONObject local=app.local(g);if(local==null)continue;boolean update=local.optBoolean("update");boolean installed=PackageChecks.installed(app,g.packageName)!=null;
            if(!Policies.libraryFilter(libraryScope,update,installed,downloading(g.id),local.optBoolean("favorite")))continue;
            visible++;LinearLayout c=card();if(update)c.setBackground(rounded(0xfffff4f5,true));cover(c,g);
            text(c,g.title+(local.optBoolean("favorite")?" · 已收藏":""),19).setTypeface(null,1);
            text(c,installed?"已安装 · "+local.optString("installed_version","正在核对版本"):local.optString("visibility","未安装或不可见"),14);
            if(update)text(c,"有更新："+local.optString("installed_version","未知")+"（"+local.optLong("installed_code")+"） → "+g.version+"（"+g.versionCode+"）",15).setTextColor(accent());
            String result=local.optString("install_result");if(!result.trim().isEmpty())text(c,result,12);
            Runnable primary=()->{if(installed)launch(g);else sources(g);};c.setOnClickListener(v->primary.run());
            LinearLayout row=new LinearLayout(this);c.addView(row);primary(row,installed?"启动游戏":"点击下载",primary);
            if(update)button(row,"下载更新",()->sources(g));button(row,"详情",()->details(g));
        }
        if(visible==0)emptyState("游戏库","此筛选下暂无游戏","当前筛选："+libraryScope+"。\n切回全部看看其他作品。","显示全部游戏",()->{libraryScope="全部";render();});
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==72){
            String source=exportingBackup;exportingBackup="";
            if(result==RESULT_OK&&data!=null&&data.getData()!=null&&!source.isEmpty())exportBackup(new File(source),data.getData());
            return;
        }
        if(request!=71||result!=RESULT_OK||data==null||data.getData()==null)return;
        importLocalApk(data.getData());
    }
    private void importLocalApk(Uri selected){
        app.io.execute(()->{try{
            String id="local-"+UUID.randomUUID();File target=new File(app.downloads,id+".apk");
            InputStream in=getContentResolver().openInputStream(selected);if(in==null)throw new IOException("无法读取选中的 APK");
            Installer.copy(in,target,Policies.MAX_FILE);
            android.content.pm.PackageInfo info=PackageChecks.archive(app,target);
            String gameId="local-"+info.packageName;JSONObject raw=new JSONObject();
            raw.put("id",gameId);raw.put("name",info.packageName);raw.put("platform","android");
            raw.put("package_name",info.packageName);raw.put("version",info.versionName);raw.put("version_code",PackageChecks.code(info));
            raw.put("description","本地导入的完整 APK，未关联官方商店；来源由你自行确认。");
            Game game=new Game(raw);JSONObject job=new JSONObject();job.put("id",id);job.put("game_id",gameId);
            job.put("name",info.packageName+".apk");job.put("status","完成");job.put("file",target.getPath());
            job.put("bytes",target.length());job.put("total",target.length());job.put("keep",true);
            job.put("sha256",DownloadService.sha256(target));
            synchronized(app){app.remember(game,true);app.local(game).put("local_only",true);app.jobs().put(job);app.save();}
            postUi(()->{page="下载";render();Installer.downloadConsent(this,app,game,keep->{try{synchronized(app){job.put("keep",keep);app.save();}Installer.install(this,app,target,game,keep);}catch(Exception e){Installer.notice(this,e.getMessage());}});});
        }catch(Exception e){postUi(()->Installer.notice(this,"导入未完成："+e.getMessage()));}});
    }
    private void launch(Game game){Intent i=getPackageManager().getLaunchIntentForPackage(game.packageName);if(i==null){Installer.notice(this,"未找到可见的可启动安装。不会启动清单以外的桌面程序。");return;}try{startActivity(i);}catch(Exception e){Installer.notice(this,e.getMessage());}}
    private long speed(JSONObject job){String status=job.optString("status");return status.equals("下载中")||status.equals("系统下载中")?Math.max(0,job.optLong("speed")):0;}
    private void downloads(){
        text(content,"下载队列",22);LinearLayout top=new LinearLayout(this);content.addView(top);button(top,"新建下载",this::newDownload);button(top,"暂停全部",this::pauseDownloads);button(content,"刷新系统任务",this::syncCloud);JSONArray jobs=app.jobs();long rate=0;int active=0;
        for(int i=0;i<jobs.length();i++){JSONObject job=jobs.optJSONObject(i);if(job==null)continue;rate+=speed(job);if(Arrays.asList("下载中","等待中","系统下载中").contains(job.optString("status")))active++;}
        text(content,"当前速度 "+size(rate)+"/s · 进行中 "+active+" 项\n应用内限速："+(app.limitMiB()>0?app.limitMiB()+" MiB/s":"不限速"),14);
        if(jobs.length()==0)emptyState("下载","下载队列很清爽","添加 HTTPS 或磁力链接，\n也可以从商店选择喜欢的作品。","添加下载链接",this::newDownload);
        for(int i=jobs.length()-1;i>=0;i--){
        JSONObject j=jobs.optJSONObject(i);if(j==null)continue;LinearLayout c=card();text(c,j.optString("name"),18);
        String status=j.optString("status");long total=j.optLong("total",-1),bytes=j.optLong("bytes",0);
        text(c,status+" · "+size(bytes)+(total>0?" / "+size(total):"")+" · "+size(speed(j))+"/s"+(j.has("peers")?"\nBT 连接 "+j.optInt("peers")+" · 上传 "+size(status.equals("下载中")?j.optLong("upload_speed"):0)+"/s":"")+"\n"+j.optString("error",""),13);
        ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setIndeterminate(total<=0);progress.setMax(1000);progress.setProgressTintList(ColorStateList.valueOf(accent()));progress.setIndeterminateTintList(ColorStateList.valueOf(accent()));if(total>0)progress.setProgress((int)Math.min(1000,bytes*1000/total));c.addView(progress);
        if(j.has("system_id"))text(c,"系统下载：限速与暂停由 Android 管理",12);
        if(!j.optString("route_name").isEmpty())text(c,"当前线路："+j.optString("route_name")+(j.optString("sha256").isEmpty()?"\n无参考摘要：仅源站":"\n完成后核对 SHA-256"),12);
        if(j.optJSONArray("probes")!=null||j.optJSONArray("errors")!=null)button(c,"查看线路测速与回退记录",()->new AlertDialog.Builder(this).setTitle("下载线路记录").setMessage("测速：\n"+j.optString("probes","暂无")+"\n\n回退：\n"+j.optString("errors","暂无")+"\n样本速度不代表完整下载速度，文件必须校验后才会完成。").setPositiveButton("关闭",null).show());
        LinearLayout actions=new LinearLayout(this);c.addView(actions);
        if(status.equals("选择文件"))button(c,"选择 BT 文件",()->selectTorrent(j));
        if(j.has("system_id")){button(actions,"系统队列",()->startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)));if(status.equals("系统下载中"))button(actions,"取消",()->cancelCloud(j));}
        else {if(!status.equals("完成")){button(actions,status.equals("下载中")||status.equals("等待中")?"暂停":"重试 / 继续",()->DownloadService.command(this,j.optString("id"),status.equals("下载中")||status.equals("等待中")?"pause":"start"));button(actions,"取消",()->new AlertDialog.Builder(this).setTitle("取消此下载？").setMessage("保留下载文件和已有分片，不删除游戏、备份或存档；之后可以继续此任务。").setPositiveButton("取消任务，保留文件",(d,w)->DownloadService.command(this,j.optString("id"),"cancel")).setNegativeButton("继续下载",null).show());}}
        if(status.equals("完成")){button(actions,"打开文件",()->openJob(j));String extracted=j.optString("extracted");if(!extracted.trim().isEmpty())button(c,"查看已解压文件",()->showExtracted(j,new File(extracted)));}
        if(!Policies.activeDownload(status)&&!DownloadService.isRunning(j.optString("id")))button(c,"移除任务记录（保留文件）",()->removeJob(j));
    }}
    private void selectTorrent(JSONObject job){JSONArray files=job.optJSONArray("torrent_files");if(files==null){Installer.notice(this,"元数据尚未就绪，请重试任务");return;}List<JSONObject> allowed=new ArrayList<>();List<String> labels=new ArrayList<>();for(int i=0;i<files.length();i++){JSONObject item=files.optJSONObject(i);if(item==null||item.optBoolean("pad"))continue;String path=item.optString("path");if(!path.toLowerCase(Locale.ROOT).matches(".*\\.(apk|zip|7z|tar|gz|bz2|xz|tgz|tbz2|txz)$"))continue;allowed.add(item);labels.add(path+" · "+size(item.optLong("size")));}if(allowed.isEmpty()){Installer.notice(this,"种子没有完整 APK 或支持的压缩文件；不会下载桌面可执行程序");return;}new AlertDialog.Builder(this).setTitle("选择一个文件（BT 下载也会上传分片）").setItems(labels.toArray(new String[0]),(d,w)->{try{synchronized(app){job.put("selected_file",allowed.get(w).getInt("index"));job.put("status","已暂停");app.save();}DownloadService.command(this,job.optString("id"),"start");}catch(Exception e){Installer.notice(this,e.getMessage());}}).setNegativeButton("取消",null).show();}
    private String size(long bytes){if(bytes<1024)return bytes+" B";if(bytes<1024*1024)return String.format(Locale.ROOT,"%.1f KiB",bytes/1024.0);return String.format(Locale.ROOT,"%.1f MiB",bytes/(1024.0*1024));}
    private void pauseDownloads(){JSONArray jobs=app.jobs();boolean system=false;for(int i=0;i<jobs.length();i++){JSONObject job=jobs.optJSONObject(i);if(job==null||!Policies.activeDownload(job.optString("status")))continue;if(job.has("system_id")){system=true;continue;}DownloadService.command(this,job.optString("id"),"pause");}if(system)Installer.notice(this,"应用内任务正在暂停。系统云盘下载只能在 Android 系统队列中控制，不会通过删除文件来假装暂停。");}
    private void removeJob(JSONObject job){
        new AlertDialog.Builder(this).setTitle("仅移除此任务记录？").setMessage(job.optString("name")+"\n下载文件、分片、解压文件、旧版备份及已安装游戏全部保留。移除后可能无法再从此记录续传；本操作不会释放文件占用的空间。")
            .setPositiveButton("仅移除记录",(d,w)->{try{synchronized(app){
                if(Policies.activeDownload(job.optString("status"))||DownloadService.isRunning(job.optString("id")))throw new IOException("请先暂停任务并等待工作线程停止");
                JSONArray jobs=app.jobs();int index=-1;for(int i=0;i<jobs.length();i++)if(jobs.optJSONObject(i)==job){index=i;break;}
                if(index<0)return;JSONArray previous=new JSONArray();for(int i=0;i<jobs.length();i++)previous.put(jobs.opt(i));jobs.remove(index);try{app.save();}catch(Exception e){app.state.put("downloads",previous);throw e;}
            }render();}catch(Exception e){Installer.notice(this,e.getMessage());}}).setNegativeButton("保留任务",null).show();
    }
    private void cancelCloud(JSONObject job){new AlertDialog.Builder(this).setTitle("由系统管理此下载").setMessage("为防止误删文件，PlayHub 不会调用系统的移除下载接口来取消任务。请前往 Android 下载队列查看并确认系统给出的取消或删除提示；退出网页登录不会撤回在途下载的 Cookie。")
        .setPositiveButton("打开系统队列",(d,w)->startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))).setNegativeButton("返回",null).show();}
    private void syncCloud(){
        if(!syncingCloud.compareAndSet(false,true))return;
        app.io.execute(()->{try{
            DownloadManager manager=getSystemService(DownloadManager.class);JSONArray jobs=app.jobs();boolean changed=false;
            for(int i=0;i<jobs.length();i++){
                JSONObject j=jobs.optJSONObject(i);if(j==null||!j.has("system_id")||!j.optString("status").equals("系统下载中"))continue;changed=true;
                try(Cursor cursor=manager.query(new DownloadManager.Query().setFilterById(j.optLong("system_id")))){
                    if(cursor==null||!cursor.moveToFirst()){synchronized(app){j.put("status","失败");j.put("error","系统下载记录已移除");}continue;}
                    int status=cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    synchronized(app){
                        long now=android.os.SystemClock.elapsedRealtime(),bytes=cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                        long previousBytes=j.optLong("bytes"),previousStamp=j.optLong("sample_time");
                        j.put("speed",previousStamp>0&&now>previousStamp?Math.max(0,bytes-previousBytes)*1000/(now-previousStamp):0);j.put("sample_time",now);
                        j.put("bytes",bytes);j.put("total",cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)));
                        if(status==DownloadManager.STATUS_SUCCESSFUL){Uri uri=manager.getUriForDownloadedFile(j.optLong("system_id"));if(uri==null){j.put("status","失败");j.put("error","系统下载文件已不可访问");}else{j.put("status","完成");j.put("content_uri",uri.toString());}}
                        else if(status==DownloadManager.STATUS_FAILED){j.put("status","失败");j.put("error","系统下载错误码："+cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)));}
                    }
                }
            }
            if(changed){synchronized(app){app.save();}app.changed();}
        }catch(Exception e){app.report(e);}finally{syncingCloud.set(false);}});
    }
    private void openJob(JSONObject j){app.io.execute(()->{try{File file=materialize(j);Game game=remembered(j.optString("game_id"));if(file.getName().toLowerCase(Locale.ROOT).endsWith(".apk")){if(game==null){postUi(()->new AlertDialog.Builder(this).setTitle("导入此完整 APK？").setMessage("这是未关联商店的下载。将读取包名、版本和签名并建立本地游戏记录；不会静默安装。首次安装的发布者身份由你确认，系统会执行最终校验。").setPositiveButton("导入并核对",(d,w)->importLocalApk(Uri.fromFile(file))).setNegativeButton("取消",null).show());}else postUi(()->Installer.install(this,app,file,game,j.optBoolean("keep",true)));}else{postUi(()->new AlertDialog.Builder(this).setTitle("解压下载文件？").setMessage("解压仅写入 PlayHub 私有目录，拒绝路径穿越、链接及超限文件。解压不会运行或安装文件。RAR、分包 APK 不支持。").setPositiveButton("解压",(d,w)->extract(j,file)).setNegativeButton("取消",null).show());}}catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});}
    private void verifyJobFile(JSONObject job,File file)throws Exception{
        long expected=job.optLong("expected_size",-1);String hash=job.optString("sha256");
        if(expected>=0&&expected!=file.length())throw new IOException("文件大小与来源元数据不符");
        if(!hash.isEmpty()&&(!hash.matches("[0-9a-fA-F]{64}")||!hash.equalsIgnoreCase(DownloadService.sha256(file))))throw new IOException("文件 SHA-256 与来源不符，禁止安装或解压");
    }
    private File materialize(JSONObject j)throws Exception{
        String path=j.optString("file");if(!path.trim().isEmpty()){
            File f=new File(path).getCanonicalFile();if(!f.getPath().startsWith(app.downloads.getCanonicalPath()+File.separator)||!f.isFile())throw new IOException("下载文件不存在或越界");verifyJobFile(j,f);return f;
        }
        String source=j.optString("content_uri");if(source.trim().isEmpty())throw new IOException("系统下载文件不可访问");Uri uri=Uri.parse(source);if(!"content".equals(uri.getScheme()))throw new IOException("系统下载 URI 无效");
        File target=new File(app.downloads,j.getString("id")+"-"+Policies.fileName(j.getString("name"))),part=new File(app.downloads,target.getName()+".part");
        InputStream in=getContentResolver().openInputStream(uri);if(in==null)throw new IOException("无法读取系统下载");Installer.copy(in,part,Policies.MAX_FILE);verifyJobFile(j,part);
        if(!part.renameTo(target))throw new IOException("无法保存系统下载文件");synchronized(app){j.put("file",target.getPath());app.save();}return target;
    }
    private void extract(JSONObject j,File file){app.io.execute(()->{try{File dir=SafeExtractor.extract(file,app.extraction);synchronized(app){j.put("extracted",dir.getPath());app.save();}postUi(()->{render();showExtracted(j,dir);});}catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});}
    private void showExtracted(JSONObject j,File directory){app.io.execute(()->{try{File root=directory.getCanonicalFile();if(!root.getPath().startsWith(app.extraction.getCanonicalPath()+File.separator))throw new IOException("解压目录越界");List<File> files=new ArrayList<>();walk(root,files);postUi(()->{String[] names=new String[files.size()];for(int i=0;i<names.length;i++)names[i]=root.toPath().relativize(files.get(i).toPath()).toString();new AlertDialog.Builder(this).setTitle("已解压文件（仅完整 APK 可安装）").setItems(names,(d,w)->{File chosen=files.get(w);if(!chosen.getName().toLowerCase(Locale.ROOT).endsWith(".apk")){Installer.notice(this,"该文件仅保留在私有解压目录，不会执行。");return;}Game game=remembered(j.optString("game_id"));if(game==null){new AlertDialog.Builder(this).setTitle("导入解压出的 APK？").setMessage("未关联商店：读取包名、版本和签名后建立本地记录，再请求系统确认。请自行确认来源。").setPositiveButton("导入并核对",(dialog,index)->importLocalApk(Uri.fromFile(chosen))).setNegativeButton("取消",null).show();return;}app.io.execute(()->{try{PackageChecks.validate(app,chosen,game);File target=new File(app.downloads,j.optString("id")+"-"+Policies.fileName(chosen.getName()));File part=new File(app.downloads,target.getName()+".part");Installer.copy(new FileInputStream(chosen),part,Policies.MAX_FILE);if(!part.renameTo(target))throw new IOException("无法保存待安装 APK");postUi(()->Installer.install(this,app,target,game,j.optBoolean("keep",true)));}catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});}).setNegativeButton("关闭",null).show();});}catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});}
    private void walk(File directory,List<File> out)throws IOException{File[] children=directory.listFiles();if(children==null)return;for(File file:children){if(java.nio.file.Files.isSymbolicLink(file.toPath()))throw new IOException("拒绝符号链接");if(file.isDirectory())walk(file,out);else out.add(file);if(out.size()>Policies.MAX_ENTRIES)throw new IOException("文件数量超限");}}
    private void showBackups(){
        app.io.execute(()->{try{
            File[] entries=app.backups.listFiles();List<File> files=new ArrayList<>();List<String> labels=new ArrayList<>();
            if(entries!=null){Arrays.sort(entries,Comparator.comparing(File::getName,String.CASE_INSENSITIVE_ORDER));
                for(File entry:entries){
                    if(!entry.getName().toLowerCase(Locale.ROOT).endsWith(".apk"))continue;
                    try{File file=Policies.backupApk(app.backups,entry);android.content.pm.PackageInfo info=PackageChecks.archive(app,file);
                        files.add(file);labels.add(info.packageName+" · "+info.versionName+"（"+PackageChecks.code(info)+"） · "+size(file.length()));
                    }catch(Exception ignored){/* 不提供无效或越界文件作为可导出备份。 */}
                }
            }
            postUi(()->{if(isFinishing()||isDestroyed())return;
                if(files.isEmpty()){Installer.notice(this,"暂无可读取的完整旧 APK 备份。备份不包含游戏存档；split 安装不能只靠一个 APK 完整备份。");return;}
                new AlertDialog.Builder(this).setTitle("保留的旧 APK · 点击导出副本")
                    .setItems(labels.toArray(new String[0]),(dialog,index)->chooseBackupDestination(files.get(index)))
                    .setNegativeButton("关闭",null).show();
            });
        }catch(Exception e){postUi(()->Installer.notice(this,e.getMessage()));}});
    }
    private void chooseBackupDestination(File requested){
        try{
            File source=Policies.backupApk(app.backups,requested);
            if(!exportingBackup.isEmpty()){Installer.notice(this,"已有备份正在选择导出位置，请先完成或取消。");return;}
            exportingBackup=source.getCanonicalPath();
            Intent create=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_TITLE,source.getName());
            startActivityForResult(create,72);
        }catch(Exception e){exportingBackup="";Installer.notice(this,"无法导出备份："+e.getMessage());}
    }
    private void exportBackup(File requested,Uri destination){
        app.io.execute(()->{try{
            if(!"content".equals(destination.getScheme())||(app.getPackageName()+".apk").equals(destination.getAuthority()))
                throw new IOException("请选择系统文件选择器中的目标文档");
            File source=Policies.backupApk(app.backups,requested);PackageChecks.archive(app,source);
            long expectedSize=source.length();String expectedHash=DownloadService.sha256(source);
            OutputStream output=getContentResolver().openOutputStream(destination,"w");
            if(output==null)throw new IOException("无法写入选定位置");
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");long copied=0;
            try(OutputStream out=output;InputStream in=new FileInputStream(source)){
                byte[] buffer=new byte[65536];int count;
                while((count=in.read(buffer))!=-1){copied+=count;if(copied>expectedSize||copied>Policies.MAX_FILE)throw new IOException("备份复制期间长度变化");out.write(buffer,0,count);digest.update(buffer,0,count);}
                out.flush();
            }
            StringBuilder hash=new StringBuilder();for(byte value:digest.digest())hash.append(String.format(Locale.ROOT,"%02x",value&255));
            Policies.backupApk(app.backups,requested);
            if(!Policies.matchesOwnedApk(expectedSize,expectedHash,copied,hash.toString())||source.length()!=expectedSize||!expectedHash.equals(DownloadService.sha256(source)))
                throw new IOException("导出期间源备份发生变化，目标副本不可使用");
            postUi(()->Installer.notice(this,"旧 APK 副本已写入所选位置，原备份仍保留。它不包含游戏存档；系统可能拒绝降级安装，请勿为降级先卸载游戏。"));
        }catch(Exception e){postUi(()->Installer.notice(this,"导出未完成："+e.getMessage()+"。原备份未删除；目标位置可能有不完整副本。"));}});
    }
    private void checkLauncherUpdate(){
        if(checkingLauncher){Installer.notice(this,"正在检查官方安卓发布包，请稍候。");return;}checkingLauncher=true;
        app.io.execute(()->{try{
            JSONArray releases=new JSONArray(Net.text("https://api.github.com/repos/jkzhangc/playhub-launcher/releases?per_page=20",8*1024*1024));
            List<SourceResolver.Choice> choices=new ArrayList<>();String tag="";
            for(int i=0;i<releases.length()&&choices.isEmpty();i++){
                JSONObject release=releases.getJSONObject(i);if(release.optBoolean("draft"))continue;
                JSONArray assets=release.optJSONArray("assets");if(assets==null)continue;
                for(int j=0;j<assets.length();j++){
                    JSONObject asset=assets.getJSONObject(j);String name=asset.optString("name"),url=asset.optString("browser_download_url");
                    if(!name.toLowerCase(Locale.ROOT).endsWith(".apk"))continue;Policies.https(url);
                    if(!java.net.URI.create(url).getHost().equalsIgnoreCase("github.com")||!java.net.URI.create(url).getPath().startsWith("/jkzhangc/playhub-launcher/releases/download/"))throw new IOException("官方发布包地址不符");
                    choices.add(new SourceResolver.Choice(Policies.fileName(name),url,asset.optLong("size",-1),SourceResolver.assetSha(asset,new JSONObject()),"direct"));
                }
                if(!choices.isEmpty())tag=release.optString("tag_name");
            }
            String releaseTag=tag;
            postUi(()->{checkingLauncher=false;if(isFinishing()||isDestroyed())return;
                if(choices.isEmpty()){Installer.notice(this,"官方最近 20 条发布记录中尚未找到安卓 APK。当前版本："+BuildConfig.VERSION_NAME+"。不会下载 PC 安装包或第三方更新器。");return;}
                String[] names=new String[choices.size()];for(int i=0;i<names.length;i++)names[i]=choices.get(i).name();
                new AlertDialog.Builder(this).setTitle("官方安卓包 · "+releaseTag).setMessage("当前："+BuildConfig.VERSION_NAME+"\n发布标签仅供参考；下载后按真实 versionCode、包名和签名核对。安装交由系统确认，不能降级或静默替换。")
                    .setPositiveButton("选择 APK",(d,w)->new AlertDialog.Builder(this).setTitle("选择官方 APK").setItems(names,(dialog,index)->{try{
                        Game launcher=new Game(new JSONObject().put("id","playhub-launcher-self").put("name","PlayHub 启动器更新").put("platform","android").put("package_name",getPackageName()).put("version",releaseTag));
                        Installer.downloadConsent(this,app,launcher,keep->queue(launcher,choices.get(index),keep));
                    }catch(Exception e){Installer.notice(this,e.getMessage());}}).setNegativeButton("取消",null).show()).setNegativeButton("取消",null).show();
            });
        }catch(Exception e){postUi(()->{checkingLauncher=false;Installer.notice(this,"检查未完成："+e.getMessage()+"。没有自动下载安装更新。");});}});
    }
    private void openMirrorPage(String url,String description){
        new AlertDialog.Builder(this).setTitle("打开第三方镜像服务？").setMessage(description+"\n\n将使用系统浏览器打开；服务方可看到你的访问 IP。PlayHub 不会附带令牌、Cookie、私有地址或自动执行下载。")
            .setPositiveButton("打开网页",(dialog,index)->{try{Policies.https(url);startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(Exception e){Installer.notice(this,e.getMessage());}}).setNegativeButton("取消",null).show();
    }
    private void importAkamsNodes(){
        if(loadingMirrorNodes){Installer.notice(this,"正在读取节点列表，请稍候。");return;}
        new AlertDialog.Builder(this).setTitle("从 Akams 读取节点？").setMessage("只读取你推荐站点的公开页面与同站脚本，不上传游戏地址或登录信息。读取成功后由你选择最多 5 个节点，不自动启用站点新增域名。")
            .setPositiveButton("读取列表",(dialog,index)->{loadingMirrorNodes=true;app.io.execute(()->{try{List<String> nodes=AkamsNodes.fetch();postUi(()->{loadingMirrorNodes=false;chooseAkamsNodes(nodes);});}catch(Exception e){loadingMirrorNodes=false;postUi(()->Installer.notice(this,"节点读取失败："+e.getMessage()+"。原已确认节点不变。"));}});}).setNegativeButton("取消",null).show();
    }
    private void chooseAkamsNodes(List<String> nodes){
        boolean[] selected=new boolean[nodes.size()];JSONArray previous=app.settings().optJSONArray("github_akams_nodes");if(previous!=null)for(int i=0;i<nodes.size();i++)for(int j=0;j<previous.length();j++)if(nodes.get(i).equals(previous.optString(j)))selected[i]=true;
        new AlertDialog.Builder(this).setTitle("选择 Akams 节点（最多 5 个）").setMultiChoiceItems(nodes.toArray(new String[0]),selected,(dialog,index,checked)->{int count=0;for(boolean value:selected)if(value)count++;if(checked&&count>5){selected[index]=false;((AlertDialog)dialog).getListView().setItemChecked(index,false);Installer.notice(this,"最多选择 5 个节点，避免过多测速与失败等待。");return;}selected[index]=checked;})
            .setPositiveButton("确认所选节点",(dialog,index)->{JSONArray result=new JSONArray();StringBuilder hosts=new StringBuilder();for(int i=0;i<nodes.size();i++)if(selected[i]){result.put(nodes.get(i));hosts.append("\n• " ).append(nodes.get(i));}
                new AlertDialog.Builder(this).setTitle("允许这些第三方节点？").setMessage("这些服务由各自运营方提供，不是 GitHub 官方。下载地址及访问 IP 会交给你选中的节点，完成后仍核对可信 SHA-256："+hosts+"\n\n仅保存所选节点；请在允许的镜像线路中勾选 Akams，并选择下载方式后使用。").setPositiveButton("确认保存",(d,w)->saveSetting("github_akams_nodes",result)).setNegativeButton("取消",null).show();
            }).setNegativeButton("取消",null).show();
    }
    private void mirrorSettings(){
        LinearLayout box=card();text(box,"GitHub 文件下载加速",18);
        String mode=app.settings().optString("github_mode","origin");String label=mode.equals("auto")?"短测速选择线路":mode.equals("mirror")?"镜像优先，失败回退":mode.equals("smart")?"源站优先，失败回退":"仅官方源站";
        text(box,"仅对公开 GitHub Release 附件生效；有可信 SHA-256 才使用第三方镜像。商店清单、API、登录、网盘及带 Token 的链接不走镜像。",13);
        button(box,"下载方式："+label,()->{String[] labels={"仅官方源站","源站优先，失败尝试所选镜像","短测速选择较快线路","所选镜像优先，失败回退源站"},values={"origin","smart","auto","mirror"};int index=Arrays.asList(values).indexOf(app.settings().optString("github_mode","origin"));
            new AlertDialog.Builder(this).setTitle("GitHub 下载方式").setSingleChoiceItems(labels,Math.max(0,index),(dialog,chosen)->{dialog.dismiss();Runnable save=()->saveSetting("github_mode",values[chosen]);if(chosen==0)save.run();else new AlertDialog.Builder(this).setTitle("启用第三方传输？").setMessage("镜像运营方会看到公开文件地址和访问 IP；PlayHub 不发送登录信息，文件下载后必须通过可信 SHA-256 校验。无参考哈希时只用源站。").setPositiveButton("同意并启用",(d,w)->save.run()).setNegativeButton("取消",null).show();}).setNegativeButton("取消",null).show();
        });
        button(box,"选择允许的镜像线路",()->{
            List<String> routeIds=new ArrayList<>(),routeNames=new ArrayList<>();for(int i=0;i<GithubMirrors.IDS.length;i++)if(!"tuna".equals(GithubMirrors.IDS[i])){routeIds.add(GithubMirrors.IDS[i]);routeNames.add(GithubMirrors.LABELS[i]);}
            String[] ids=routeIds.toArray(new String[0]),names=routeNames.toArray(new String[0]);boolean[] enabled=new boolean[ids.length];JSONArray existing=app.settings().optJSONArray("github_mirrors");
            if(existing!=null)for(int i=0;i<ids.length;i++)for(int k=0;k<existing.length();k++)if(ids[i].equals(existing.optString(k)))enabled[i]=true;
            new AlertDialog.Builder(this).setTitle("允许的下载镜像").setMultiChoiceItems(names,enabled,(dialog,index,checked)->enabled[index]=checked).setPositiveButton("保存所选线路",(dialog,index)->{JSONArray result=new JSONArray();for(int i=0;i<ids.length;i++)if(enabled[i])result.put(ids[i]);new AlertDialog.Builder(this).setTitle("保存第三方线路？").setMessage("选中的第三方服务可看到你下载的公开文件地址及访问 IP。TUNA、gitclone、Gitee 在本版仅提供下方手动入口，不参与自动下载；实验线路失败会回退，不保证持续可用。").setPositiveButton("确认保存",(d,w)->saveSetting("github_mirrors",result)).setNegativeButton("取消",null).show();}).setNegativeButton("取消",null).show();
        });
        text(box,"测速每条线路最多读取 256 KiB 样本；测速不代表完整文件校验通过。跨线路分片不混用，失败不会安装文件。",12);
        button(box,"从 Akams 获取可选节点",this::importAkamsNodes);
        button(box,"Akams 推荐镜像 / 节点列表",()->openMirrorPage("https://github.akams.cn/","你推荐的 GitHub 加速入口。该站聚合多家第三方节点，节点不等于站点本身。"));
        button(box,"其他镜像与项目目录",()->{String[] names={"bgithub.xyz（实验）","github.ur1.fun（实验）","GH-Proxy","GHProxy.net","清华 TUNA GitHub Release（仅已收录项目）","gitclone.com（仅代码克隆加速）","Gitee（独立项目，需核对来源）"},urls={"https://bgithub.xyz/","https://github.ur1.fun/","https://gh-proxy.com/","https://ghproxy.net/","https://mirrors.tuna.tsinghua.edu.cn/github-release/","https://gitclone.com/","https://gitee.com/"};new AlertDialog.Builder(this).setTitle("镜像与项目服务").setItems(names,(dialog,index)->openMirrorPage(urls[index],names[index]+"。不能将所有服务当成任意 GitHub 文件的通用代理；请核对项目及版本。")).setNegativeButton("返回",null).show();});
    }
    private void saveSetting(String key,Object value){try{app.setting(key,value);render();}catch(Exception e){Installer.notice(this,e.getMessage());}}
    private void settings(){
        text(content,"让 PlayHub 更顺手",23);text(content,"外观、连接与下载偏好",12);connectionCard();
        LinearLayout routes=card();text(routes,"商店连接",18);text(routes,"原始地址连接失败时，自动尝试同仓库的官方 API。两条线路都不需要填写 GitHub 令牌。",13);
        String selected=app.settings().optString("catalog_route","auto");String routeLabel=selected.equals("api")?"官方 API 优先":selected.equals("raw")?"原始文件优先":"自动选择";
        button(routes,"连接方式："+routeLabel,()->{
            String[] names={"自动选择（失败后切换官方线路）","原始文件优先（GitHub Raw）","官方 API 优先（GitHub Contents）"},values={"auto","raw","api"};int current=Arrays.asList(values).indexOf(app.settings().optString("catalog_route","auto"));
            new AlertDialog.Builder(this).setTitle("选择官方商店线路").setSingleChoiceItems(names,Math.max(0,current),(dialog,index)->{dialog.dismiss();saveSetting("catalog_route",values[index]);app.refresh();}).setNegativeButton("取消",null).show();
        });
        button(routes,"查看连接详情 / 重试",this::showNetworkStatus);text(routes,"仅切换商店清单线路，不会代理整台手机、网盘或游戏大文件。若两条官方线路都不可达，请更换网络后重试。",12);
        mirrorSettings();
        LinearLayout appearance=card();text(appearance,"外观",18);text(appearance,"主题颜色",13);
        LinearLayout colors=new LinearLayout(this);appearance.addView(colors);
        button(colors,"蓝色"+(accent()==0xff2563eb?" · 当前":""),()->saveSetting("theme","blue"));
        button(colors,"绿色"+(accent()==0xff16835d?" · 当前":""),()->saveSetting("theme","green"));
        Switch animations=new Switch(this);animations.setText("页面切换动效");animations.setChecked(app.settings().optBoolean("animations",true));animations.setThumbTintList(ColorStateList.valueOf(accent()));appearance.addView(animations);
        animations.setOnCheckedChangeListener((v,on)->saveSetting("animations",on));
        LinearLayout network=card();text(network,"下载限速（MiB/s，0 为不限速）",17);EditText limit=new EditText(this);
        limit.setSingleLine(true);limit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        limit.setText(String.valueOf(app.limitMiB()));network.addView(limit);
        button(network,"保存并立即应用限速",()->{try{double value=Double.parseDouble(limit.getText().toString().trim());if(!Double.isFinite(value)||value<0||value>1024)throw new IllegalArgumentException("请输入 0–1024 之间的 MiB/s");saveSetting("limit_mib",value);}catch(Exception e){Installer.notice(this,"限速无效："+e.getMessage());}});
        text(network,"HTTP 与 BT 共用单任务下载队列，限速保存后即时生效。BT 同时上传分片。官方云盘网页下载由 Android 系统管理，PlayHub 无法控制其限速或暂停；速度为系统进度采样。",13);
        LinearLayout launcher=card();text(launcher,"PlayHub "+BuildConfig.VERSION_NAME,18);text(launcher,"检查官方仓库的安卓发布包。下载后需由 Android 系统核验签名并确认安装，不静默更新。",13);button(launcher,"检查启动器更新",this::checkLauncherUpdate);
        LinearLayout backups=card();text(backups,"旧版 APK 备份",18);text(backups,"选择更新时的“是”会保存可读取的完整旧 APK。建议导出到你自己选择的位置；卸载 PlayHub 会删除私有备份，但不会主动删除你导出的副本。",13);button(backups,"查看 / 导出保留的旧 APK",this::showBackups);
        text(content,"设置与数据边界",22);text(content,"安卓独立商店与游戏库，不读取 PC 登录和桌面安装记录。\n应用私有目录保存下载、解压内容与旧 APK 备份；卸载 PlayHub 会删除这些文件。\n保留旧 APK 不等于备份游戏存档，也不能保证同包双版本并装。\n所有安装均交由 Android 系统确认。",15);text(content,"商店地址\n"+Catalog.URL,12);button(content,"立即核对游戏版本",()->{app.refresh();syncCloud();});button(content,"清除云网页登录",()->new AlertDialog.Builder(this).setMessage("清除 PlayHub WebView 的 Cookie 与网页存储？").setPositiveButton("清除",(d,w)->{android.webkit.CookieManager.getInstance().removeAllCookies(ok->android.webkit.CookieManager.getInstance().flush());android.webkit.WebStorage.getInstance().deleteAllData();}).setNegativeButton("取消",null).show());text(content,"本地状态："+(app.storeHealthy?"可读写":"只读，已保留损坏数据")+"\n版本："+BuildConfig.VERSION_NAME,13);}
}
