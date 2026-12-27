package free.rewind;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    static final String BASE="https://appassets.androidplatform.net/";
    static final int FILES=41, FOLDER=42;
    static final ExecutorService jobs=Executors.newSingleThreadExecutor();
    Archive archive;
    FrameLayout root,playback;
    VideoView video;
    File playingTemp;
    AlertDialog password;
    WebView web;
    boolean ready,busy,choosing;
    volatile boolean cancel,closed,paused;
    volatile long session=0;
    final ArrayList<String> pending=new ArrayList<>();

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        archive=new Archive(this);
        jobs.execute(()->{try{archive.recover();}catch(Exception e){notice("error","Unable to check storage. Reopen Rewind after freeing space.");}});
        root=new FrameLayout(this);
        root.setBackgroundColor(0xfff8f6f0);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v,i)->{
            android.graphics.Insets a=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            v.setPadding(a.left,a.top,a.right,a.bottom);return WindowInsets.CONSUMED;
        });
        setContentView(root);
        startWeb();
    }
    void startWeb(){
        web=new WebView(this);
        web.setBackgroundColor(0xfff8f6f0);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setSaveEnabled(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings opt=web.getSettings();
        opt.setJavaScriptEnabled(true);
        opt.setDomStorageEnabled(false);
        opt.setAllowFileAccess(false);opt.setAllowContentAccess(false);
        opt.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        opt.setBlockNetworkLoads(true);opt.setCacheMode(WebSettings.LOAD_NO_CACHE);
        opt.setBuiltInZoomControls(false);
        web.addJavascriptInterface(new Bridge(),"Rewind");
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){return resource(r.getUrl());}
            @Override public void onPageFinished(WebView v,String url){
                if(v!=web||!url.equals(BASE+"index.html"))return;
                ready=true;
                for(String event:pending)v.evaluateJavascript(event,null);
                pending.clear();
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){
                ready=false;root.removeView(v);v.destroy();web=null;endPlayer();lock();
                Button retry=new Button(MainActivity.this);retry.setText("Reopen Rewind");
                retry.setOnClickListener(view->{root.removeView(retry);startWeb();});
                root.addView(retry);return true;
            }
        });
        root.addView(web,new FrameLayout.LayoutParams(-1,-1));
        web.loadUrl(BASE+"index.html");
    }
    WebResourceResponse resource(Uri uri){
        if(!closed&&uri.toString().startsWith(BASE)){
            String p=uri.getEncodedPath();
            try{
                if(p!=null&&p.matches("/(index\\.html|art\\.js|app\\.js|style\\.css|dm\\.ttf|fraunces\\.ttf)")){
                    String mime=p.endsWith(".html")?"text/html":p.endsWith(".css")?"text/css":p.endsWith(".js")?"application/javascript":"font/ttf";
                    return new WebResourceResponse(mime,p.endsWith(".ttf")?null:"UTF-8",getAssets().open(p.substring(1)));
                }
                if(p!=null&&p.matches("/v?[pt]/[1-9][0-9]{0,17}")){
                    boolean priv=p.startsWith("/v");
                    long ticket=session;
                    if(priv&&paused)throw new IOException();
                    byte[] data=archive.preview(Long.parseLong(uri.getLastPathSegment()),p.contains("p/"),priv);
                    if(priv&&(paused||session!=ticket||!archive.vault.unlocked()))throw new IOException();
                    return new WebResourceResponse(data[0]==(byte)137?"image/png":"image/jpeg",null,200,"OK",
                        Collections.singletonMap("Cache-Control","private, no-store"),new ByteArrayInputStream(data));
                }
            }catch(Exception|OutOfMemoryError ignored){}
        }
        return new WebResourceResponse("text/plain","UTF-8",404,"Missing",null,new ByteArrayInputStream(new byte[0]));
    }
    public final class Bridge {
        @JavascriptInterface public String query(String op,String json){
            try{
                if(closed)throw new IOException();
                JSONObject p=new JSONObject(json);
                switch(op){
                    case "summary":return archive.summary().toString();
                    case "page":return archive.page(p).toString();
                    case "get":return archive.get(p.getLong("id")).json().toString();
                }
            }catch(Exception ignored){}
            return "{\"error\":\"This memory is locked or unavailable. Try opening the timeline again.\"}";
        }
        @JavascriptInterface public void act(String op,String json){
            runOnUiThread(()->{
                if(closed||paused)return;
                if(op.equals("cancel")){cancel=true;return;}
                if(op.equals("lock")){lock();return;}
                if(busy||choosing||password!=null||video!=null)return;
                try{action(op,new JSONObject(json));}catch(Exception e){notice("error","Please try again.");}
            });
        }
    }
    static JSONObject text(String t){
        try{return new JSONObject().put("text",t);}catch(JSONException e){throw new IllegalArgumentException(e);}
    }
    void notice(String kind,String t){deliver(kind,text(t));}
    void deliver(String kind,JSONObject value){
        String event="window.receive("+JSONObject.quote(kind)+",JSON.parse("+JSONObject.quote(value.toString())+"))";
        runOnUiThread(()->{
            if(closed||isFinishing())return;
            if(ready&&web!=null)web.evaluateJavascript(event,null);
            else if(!kind.equals("progress"))pending.add(event);
        });
    }
    interface Work {void run()throws Exception;}
    void run(String title,boolean cancellable,Work work){
        busy=true;cancel=false;
        if(title!=null){
            JSONObject status=text(title);
            try{status.put("cancel",cancellable);}catch(JSONException ignored){}
            deliver("busy",status);
        }
        jobs.execute(()->{
            try{work.run();}
            catch(CancellationException e){notice("done","Stopped.");}
            catch(OutOfMemoryError e){notice("error","This device ran low on memory. Try a smaller selection.");}
            catch(Exception e){
                String reason=e.getMessage();
                if(cancel)notice("done","Stopped.");
                else if(e instanceof IOException&&reason!=null&&reason.length()<175&&!reason.contains("/"))notice("error",reason);
                else notice("error","Couldn’t finish. Check device storage and file access, then try again.");
            }finally{runOnUiThread(()->busy=false);}
        });
    }
    void action(String op,JSONObject p)throws Exception{
        long id=p.optLong("id");
        switch(op){
            case "exit":moveTaskToBack(true);break;
            case "files":case "folder":
                boolean folder=op.equals("folder");
                Intent i=folder?new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE):
                    new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
                try{choosing=true;startActivityForResult(i,folder?FOLDER:FILES);}
                catch(Exception e){choosing=false;notice("error","No Android document picker available.");}
                break;
            case "change":run(null,false,()->{archive.change(p);notice("changed","");});break;
            case "remove":run(null,false,()->{archive.remove(id);notice("refresh","Removed from Rewind.");});break;
            case "save":run("Saving a copy…",false,()->{
                Archive.Item x=archive.get(id);
                if(x.safe)throw new IOException("Restore this memory to your timeline first.");
                String ext=MimeTypeMap.getSingleton().getExtensionFromMimeType(x.mime);
                if(ext==null)ext=x.mime.startsWith("video/")?"mp4":"jpg";
                String dest=publish(archive.viewFile(x),x.mime,"Rewind-"+id+"."+ext,x.t);
                notice("done","Copy saved in "+dest);
            });break;
            case "recap":int year=p.getInt("year");run("Preparing recap…",true,()->recap(year));break;
            case "unlock":password(null);break;
            case "protect":
                boolean target=p.getBoolean("target");
                if(archive.vault.unlocked())run("Moving memory…",false,()->move(id,target));
                else if(target)password(id);
                else notice("error","Unlock the private album first.");
                break;
            case "play":long ticket=session;run("Opening video…",false,()->{
                Archive.Item x=archive.get(id);
                if(!x.mime.startsWith("video/"))throw new IOException();
                File file=archive.viewFile(x);
                runOnUiThread(()->{
                    notice("done","");
                    if(!closed&&!paused&&session==ticket&&(!x.safe||archive.vault.unlocked()))player(file,x.safe);
                    else if(x.safe)file.delete();
                });
            });break;
        }
    }
    @Override public void onActivityResult(int code,int result,Intent intent){
        super.onActivityResult(code,result,intent);
        if(code!=FILES&&code!=FOLDER)return;
        choosing=false;
        if(result!=RESULT_OK||intent==null)return;
        LinkedHashSet<Uri> unique=new LinkedHashSet<>();
        if(intent.getData()!=null)unique.add(intent.getData());
        ClipData data=intent.getClipData();
        if(data!=null)for(int i=0;i<data.getItemCount();i++){
            Uri u=data.getItemAt(i).getUri();if(u!=null)unique.add(u);
        }
        if(unique.isEmpty()){notice("error","Select files from storage on this device.");return;}
        run("Reading your files…",true,()->{
            Archive.Incoming sink=archive.new Incoming(new Archive.Status(){
                long last;
                public boolean cancelled(){return closed||cancel;}
                public void progress(String description){
                    long now=SystemClock.elapsedRealtime();
                    if(now-last>=200){notice("progress",description);last=now;}
                }
            });
            try{
                List<Uri> uris=code==FOLDER?Importer.scanTree(this,unique.iterator().next(),sink):new ArrayList<>(unique);
                Importer.run(this,uris,sink);
            }catch(CancellationException|InterruptedIOException e){if(!cancel&&!closed)throw e;}
            catch(Exception e){sink.skipped("Import was interrupted. Keep your originals, check free space and try again.");}
            deliver("report",sink.report().put("stopped",cancel));
        });
    }
    String publish(File src,String mime,String name,long time)throws Exception{
        boolean movie=mime.startsWith("video/");
        String dir=(movie?Environment.DIRECTORY_MOVIES:Environment.DIRECTORY_PICTURES)+"/Rewind";
        ContentResolver resolver=getContentResolver();
        ContentValues values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,dir);
        values.put(MediaStore.MediaColumns.MIME_TYPE,mime);
        if(time>0)values.put(MediaStore.MediaColumns.DATE_TAKEN,time);
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri uri=resolver.insert(movie?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
        if(uri==null)throw new IOException("Unable to create a gallery copy.");
        boolean done=false;
        try{
            try(FileInputStream in=new FileInputStream(src);OutputStream out=resolver.openOutputStream(uri,"w")){
                if(out==null)throw new IOException("Your gallery is unavailable.");
                byte[] b=new byte[128*1024];int n;
                while((n=in.read(b))!=-1){if(cancel||closed)throw new CancellationException();out.write(b,0,n);}
            }
            if(closed||cancel)throw new CancellationException();
            values.clear();values.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(resolver.update(uri,values,null,null)<1)throw new IOException("Couldn’t finish the gallery copy.");
            done=true;return dir;
        }finally{if(!done)try{resolver.delete(uri,null,null);}catch(Exception ignored){}}
    }
    void recap(int year)throws Exception{
        File out=new File(archive.tempDir,UUID.randomUUID()+".mp4");
        try{
            Recap.create(archive.shots(year),"My "+year,out,new Recap.Progress(){
                int last=-1;
                public boolean cancelled(){return closed||cancel;}
                public void update(int n,int total){
                    int p=100*n/Math.max(1,total);
                    if(p!=last){last=p;notice("progress","Making your recap · "+p+"%");}
                }
            });
            if(cancel||closed)throw new CancellationException();
            String dir=publish(out,"video/mp4","Rewind-"+year+"-"+System.currentTimeMillis()+".mp4",0);
            notice("saved","Your "+year+" video is in "+dir+". Open your gallery to watch or share it.");
        }catch(CancellationException e){throw e;}
        catch(Exception e){throw new IOException("Couldn’t export this video. Check free space and try a year with readable photos or videos. This feature requires an H.264 encoder.",e);}
        finally{out.delete();}
    }
    void move(long id,boolean toPrivate)throws Exception{
        try{archive.protect(id,toPrivate);}
        finally{if(toPrivate)archive.vault.lock();}
        notice("refresh",toPrivate?"Moved to Private. Album locked.":"Restored to your timeline.");
        if(toPrivate)runOnUiThread(()->secure(false));
    }
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    EditText passField(String hint){
        EditText edit=new EditText(this);
        edit.setHint(hint);edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        edit.setSaveEnabled(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return edit;
    }
    static char[] take(EditText edit){
        Editable e=edit.getText();char[] out=new char[e.length()];
        e.getChars(0,out.length,out,0);e.clear();return out;
    }
    void password(Long moveId){
        boolean create=!archive.vault.configured();
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22),dp(10),dp(22),0);
        EditText first=passField("Password"),second=passField("Confirm password");
        body.addView(first);if(create)body.addView(second);
        AlertDialog d=new AlertDialog.Builder(this).setTitle(create?"Set up Private":"Unlock Private")
            .setMessage(create?"Use at least 8 characters. Your password can’t be recovered. Keep another copy of your files.":"Enter your private album password.")
            .setView(body).setNegativeButton("Cancel",null).setPositiveButton(create?"Create":"Unlock",null).create();
        password=d;
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.setOnDismissListener(dialog->{first.getText().clear();second.getText().clear();if(password==d)password=null;});
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(busy||paused||closed)return;
            final char[] a=take(first),b=take(second);
            boolean match=!create||Arrays.equals(a,b);
            Arrays.fill(b,(char)0);
            if(!match||Character.codePointCount(a,0,a.length)<8){
                Arrays.fill(a,(char)0);
                first.setError(match?"Use 8 characters or more.":"Passwords don’t match.");first.requestFocus();return;
            }
            d.dismiss();secure(true);
            final long ticket=session;
            run(create?"Preparing your album…":"Unlocking…",false,()->{
                boolean opened=false;
                try{
                    if(paused||session!=ticket)throw new CancellationException();
                    if(create)archive.vault.setup(a);
                    else if(!archive.vault.unlock(a))throw new IOException("Incorrect password. Try again.");
                    if(paused||session!=ticket)throw new CancellationException();
                    if(moveId==null){opened=true;notice("unlocked","");}
                    else move(moveId,true);
                }finally{
                    Arrays.fill(a,(char)0);
                    if(!opened||session!=ticket||paused){
                        archive.vault.lock();
                        runOnUiThread(()->secure(false));
                    }
                }
            });
        });
    }
    void secure(boolean flag){
        if(flag)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else if(!archive.vault.unlocked()&&!closed)getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
    void lock(){
        session++;
        archive.vault.lock();
        if(password!=null)password.dismiss();
        if(web!=null){
            WebView current=web;
            if(ready)current.evaluateJavascript("window.receive('locked',{})",ignored->{
                if(current!=web||closed)return;
                current.postOnAnimation(()->{secure(false);if(!paused&&web==current)current.setVisibility(View.VISIBLE);});
            });
            else secure(false);
        }
    }
    void player(File f,boolean priv){
        if(priv)playingTemp=f;
        playback=new FrameLayout(this);playback.setBackgroundColor(Color.BLACK);
        video=new VideoView(this);
        playback.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        Button button=new Button(this);button.setText("Close");button.setOnClickListener(v->endPlayer());
        playback.addView(button,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END));
        root.addView(playback,new FrameLayout.LayoutParams(-1,-1));
        MediaController controls=new MediaController(this);
        controls.setAnchorView(video);video.setMediaController(controls);
        video.setOnErrorListener((mp,what,extra)->{
            endPlayer();notice("error","This video can’t play on this phone. Check the original file and format.");return true;
        });
        try{video.setVideoPath(f.getAbsolutePath());video.requestFocus();video.start();}
        catch(RuntimeException e){endPlayer();notice("error","Unable to play this video.");}
    }
    void endPlayer(){
        if(video!=null){try{video.stopPlayback();}catch(RuntimeException ignored){}video=null;}
        if(playback!=null){root.removeView(playback);playback=null;}
        if(playingTemp!=null){playingTemp.delete();playingTemp=null;}
    }
    @Override public void onBackPressed(){
        if(video!=null)endPlayer();
        else if(web!=null&&ready)web.evaluateJavascript("window.goBack()",null);
        else super.onBackPressed();
    }
    @Override public void onPause(){
        paused=true;endPlayer();
        if(web!=null){web.setVisibility(View.INVISIBLE);web.onPause();}
        lock();
        super.onPause();
    }
    @Override public void onResume(){
        super.onResume();paused=false;
        if(web!=null){
            WebView current=web;current.onResume();
            if(!ready)current.setVisibility(View.VISIBLE);
            else current.evaluateJavascript("void 0",ignored->{
                if(current==web&&!paused&&!closed)current.postOnAnimation(()->{
                    if(!paused&&current==web)current.setVisibility(View.VISIBLE);
                });
            });
        }
    }
    @Override public void onDestroy(){
        closed=true;cancel=true;session++;
        if(password!=null)password.dismiss();
        endPlayer();archive.vault.lock();
        if(web!=null){root.removeView(web);web.destroy();web=null;}
        jobs.execute(archive::close);
        super.onDestroy();
    }
}
