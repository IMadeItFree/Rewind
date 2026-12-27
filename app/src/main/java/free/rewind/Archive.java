package free.rewind;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.graphics.*;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.os.StatFs;
import android.net.Uri;
import org.json.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Only app-owned copies are modified. Capture days and groupings use UTC. */
final class Archive extends SQLiteOpenHelper {
    final File mediaDir, tempDir, thumbs;
    final Vault vault;
    final Context app;
    final Semaphore decoders = new Semaphore(2,true);
    static final String COLS="id,name,mime,stamp,bytes,star,hidden,album,note,source,digest";
    static final String YEAR="strftime('%Y',stamp/1000,'unixepoch')";
    static final String DAY="strftime('%m-%d',stamp/1000,'unixepoch')";

    Archive(Context ctx) {
        super(ctx.getApplicationContext(),"rewind.db",null,1);
        app=ctx.getApplicationContext();
        mediaDir=new File(app.getFilesDir(),"media");
        tempDir=new File(app.getCacheDir(),"session");
        thumbs=new File(app.getCacheDir(),"thumbs");
        for(File d:new File[]{mediaDir,tempDir,thumbs}) if(!d.isDirectory()&&!d.mkdirs())throw new IllegalStateException("Storage unavailable");
        vault=new Vault(app);
        setWriteAheadLoggingEnabled(true);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entry(id INTEGER PRIMARY KEY AUTOINCREMENT,digest TEXT NOT NULL UNIQUE,name TEXT NOT NULL,mime TEXT NOT NULL,stamp INTEGER NOT NULL,bytes INTEGER NOT NULL,star INTEGER DEFAULT 0,hidden INTEGER DEFAULT 0,album TEXT DEFAULT '',note TEXT DEFAULT '',ref TEXT NOT NULL,source INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX timeline ON entry(hidden,stamp DESC,id DESC)");
        db.execSQL("CREATE INDEX matching ON entry(ref)");
        db.execSQL("CREATE TABLE dates(ref TEXT PRIMARY KEY,stamp INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){throw new IllegalStateException("Unexpected schema");}
    SQLiteDatabase db(){return getWritableDatabase();}
    static File[] ls(File dir){File[] f=dir.listFiles();return f==null?new File[0]:f;}
    // A move always publishes its new file before committing its new location.
    // Reconcile leftovers only in these application-owned folders at process start.
    void recover(){
        for(File f:ls(tempDir))f.delete();
        for(File f:ls(app.getFilesDir()))if(f.getName().matches("\\.rewind-.*\\.part"))f.delete();
        HashSet<String> owned=new HashSet<>();
        try(Cursor c=db().rawQuery("SELECT digest,hidden FROM entry",null)){
            while(c.moveToNext()){
                boolean safe=c.getInt(1)!=0;
                owned.add(c.getString(0)+(safe?".safe":".media"));
                if(safe)thumb(c.getString(0)).delete();
            }
        }
        for(File f:ls(mediaDir))if(f.getName().matches("(?:[a-f0-9]{64}\\.(media|safe)|.*\\.part)")&&!owned.contains(f.getName()))f.delete();
        for(File f:ls(thumbs))if(f.getName().endsWith(".part")||(f.getName().endsWith(".jpg")&&!owned.contains(f.getName().replace(".jpg",".media"))))f.delete();
    }
    File path(String key,boolean safe){return new File(mediaDir,key+(safe?".safe":".media"));}
    File thumb(String key){return new File(thumbs,key+".jpg");}
    static String hash(byte[] bytes) {
        final String hex="0123456789abcdef";
        StringBuilder s=new StringBuilder();
        for(byte b:bytes)s.append(hex.charAt((b>>4)&15)).append(hex.charAt(b&15));
        return s.toString();
    }
    static String reference(String key)throws Exception{
        if(key==null||key.isEmpty())return "";
        return hash(MessageDigest.getInstance("SHA-256").digest(key.getBytes("UTF-8")));
    }
    static final class Item {
        final long id,t,size;
        final String name,mime,digest,album,note;
        final boolean star,safe;
        final int source;
        Item(Cursor c){
            id=c.getLong(0);name=c.getString(1);mime=c.getString(2);t=c.getLong(3);size=c.getLong(4);
            star=c.getInt(5)!=0;safe=c.getInt(6)!=0;album=c.getString(7);note=c.getString(8);
            source=c.getInt(9);digest=c.getString(10);
        }
        JSONObject json()throws JSONException{
            return new JSONObject().put("id",id).put("name",name).put("mime",mime).put("t",t).put("size",size)
                .put("star",star).put("priv",safe).put("album",album).put("note",note).put("src",source);
        }
    }
    Item get(long id)throws IOException{
        try(Cursor c=db().rawQuery("SELECT "+COLS+" FROM entry WHERE id=?",new String[]{String.valueOf(id)})){
            if(c.moveToFirst()){
                Item x=new Item(c);if(!x.safe||vault.unlocked())return x;
            }
        }
        throw new IOException("This memory is unavailable or locked.");
    }
    JSONObject summary()throws Exception{
        JSONObject obj=new JSONObject().put("configured",vault.configured()).put("unlocked",vault.unlocked());
        String today=LocalDate.now().toString().substring(5);
        long jan=LocalDate.now().withDayOfYear(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        String agg="SELECT count(*),coalesce(sum(bytes),0),coalesce(sum(star),0),sum(mime LIKE 'video/%'),sum(stamp=0),max(case when stamp>0 and stamp<? and "+DAY+"=? then id end),count(case when stamp>0 and stamp<? and "+DAY+"=? then 1 end) FROM entry WHERE hidden=0";
        try(Cursor c=db().rawQuery(agg,new String[]{""+jan,today,""+jan,today})){
            c.moveToFirst();int n=0;
            for(String name:new String[]{"total","size","stars","videos","undated","today","todayCount"})obj.put(name,c.getLong(n++));
        }
        JSONArray years=new JSONArray(),albums=new JSONArray();
        try(Cursor c=db().rawQuery("SELECT "+YEAR+",count(*),max(id) FROM entry WHERE hidden=0 AND stamp>0 GROUP BY "+YEAR+" ORDER BY 1 DESC",null)){
            while(c.moveToNext())years.put(new JSONObject().put("year",c.getInt(0)).put("count",c.getInt(1)).put("cover",c.getLong(2)));
        }
        try(Cursor c=db().rawQuery("SELECT album,count(*),max(id) FROM entry WHERE hidden=0 AND album!='' GROUP BY album ORDER BY 3 DESC",null)){
            while(c.moveToNext())albums.put(new JSONObject().put("name",c.getString(0)).put("count",c.getLong(1)).put("cover",c.getLong(2)));
        }
        return obj.put("years",years).put("albums",albums);
    }
    JSONObject page(JSONObject query)throws Exception{
        ArrayList<String> args=new ArrayList<>();
        boolean hidden=query.optBoolean("priv");
        if(hidden&&!vault.unlocked())throw new IOException("Unlock your private album first.");
        String filter=hidden?"hidden=1":"hidden=0";
        switch(query.optString("filter")){
            case "star":filter+=" AND star=1";break;
            case "video":filter+=" AND mime LIKE 'video/%'";break;
            case "photo":filter+=" AND mime LIKE 'image/%'";break;
            case "undated":filter+=" AND stamp=0";break;
            case "today":
                filter+=" AND stamp>0 AND stamp<? AND "+DAY+"=?";
                args.add(""+LocalDate.now().withDayOfYear(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
                args.add(LocalDate.now().toString().substring(5));break;
        }
        int year=query.optInt("year");
        if(year>0&&year<9999){
            filter+=" AND stamp>0 AND stamp>=? AND stamp<?";args.add(""+start(year));args.add(""+start(year+1));
        }
        String a=query.optString("album"),q=query.optString("q").trim();
        if(!a.isEmpty()){filter+=" AND album=?";args.add(a);}
        if(!q.isEmpty()){filter+=" AND instr(lower(name||' '||note||' '||album),lower(?))>0";args.add(q);}
        int offset=Math.max(0,query.optInt("offset"));int limit=60;
        String order=query.optBoolean("ascending")?"stamp=0, stamp ASC,id ASC":"stamp DESC,id DESC";
        JSONArray list=new JSONArray();boolean more=false;
        try(Cursor c=db().rawQuery("SELECT "+COLS+" FROM entry WHERE "+filter+" ORDER BY "+order+" LIMIT "+(limit+1)+" OFFSET "+offset,args.toArray(new String[0]))){
            while(c.moveToNext()){
                if(list.length()==limit){more=true;break;}
                list.put(new Item(c).json());
            }
        }
        return new JSONObject().put("items",list).put("more",more);
    }
    static long start(int year){return LocalDate.of(year,1,1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();}
    static String limited(String s,int size)throws IOException{
        String clean=s.trim();
        if(clean.length()>size)throw new IOException("Please shorten your text.");
        return clean;
    }
    void change(JSONObject j)throws Exception{
        Item x=get(j.getLong("id"));ContentValues v=new ContentValues();
        if(j.has("star"))v.put("star",j.getBoolean("star")?1:0);
        if(j.has("note"))v.put("note",limited(j.getString("note"),500));
        if(j.has("album")&&!x.safe)v.put("album",limited(j.getString("album"),60));
        if(j.has("t")){
            long t=j.getLong("t");if(t<0||t>=start(9999))throw new IOException("Choose a date from 1970 onward.");
            if(t!=x.t){v.put("stamp",t);v.put("source",4);}
        }
        if(v.size()>0)db().update("entry",v,"id=?",new String[]{""+x.id});
    }
    synchronized void remove(long id)throws Exception{
        Item x=get(id);db().delete("entry","id=?",new String[]{""+id});
        path(x.digest,x.safe).delete();thumb(x.digest).delete();
    }
    synchronized void protect(long id,boolean target)throws Exception{
        Item x=get(id);
        if(!vault.unlocked())throw new IOException("Unlock your private album first.");
        if(x.safe==target)return;
        File from=path(x.digest,x.safe),to=path(x.digest,target);
        if(to.exists()&&!to.delete())throw new IOException("Please reopen Rewind before moving this memory.");
        boolean done=false;
        try{
            if(target)vault.encrypt(from,to);else vault.decrypt(from,to);
            if(!vault.unlocked())throw new IOException("Private album locked.");
            ContentValues v=new ContentValues();v.put("hidden",target?1:0);
            if(target)v.put("album","");
            if(db().update("entry",v,"id=?",new String[]{""+id})!=1)throw new IOException();
            done=true;
            if(!from.delete())throw new IOException("Moved. Restart Rewind to finish removing the old local copy.");
        }finally{if(!done)to.delete();thumb(x.digest).delete();}
    }
    File viewFile(Item x)throws Exception{
        if(!x.safe)return path(x.digest,false);
        File plain=new File(tempDir,UUID.randomUUID()+".tmp");
        vault.decrypt(path(x.digest,true),plain);
        if(!vault.unlocked()){plain.delete();throw new IOException("Album locked.");}
        return plain;
    }
    byte[] preview(long id,boolean large,boolean privateRequest)throws Exception{
        decoders.acquire();
        try{
            Item x=get(id);if(x.safe!=privateRequest)throw new IOException();
            File cache=thumb(x.digest);
            if(!large&&!x.safe&&cache.isFile())return Files.readAllBytes(cache.toPath());
            File f=viewFile(x);
            try{
                Bitmap b=MediaArt.load(f,x.mime,large?1920:440);
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try{
                    boolean alpha=b.hasAlpha();
                    if(!b.compress(alpha?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,large?91:84,out))throw new IOException();
                }finally{b.recycle();}
                byte[] bytes=out.toByteArray();
                synchronized(this){
                    Item now=get(id);if(now.safe!=privateRequest)throw new IOException();
                    if(!large&&!x.safe&&bytes.length<500000)try{
                        File stage=File.createTempFile("preview",".part",thumbs);
                        try{Files.write(stage.toPath(),bytes);stage.renameTo(cache);}finally{stage.delete();}
                    }catch(IOException ignored){}
                }
                return bytes;
            }finally{if(x.safe)f.delete();}
        }finally{decoders.release();}
    }
    List<Recap.Shot> shots(int year)throws Exception{
        if(year<1970||year>=9999)throw new IOException("Choose a year with dated memories.");
        List<Recap.Shot> shots=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT digest,mime,stamp FROM entry WHERE hidden=0 AND stamp>0 AND stamp>=? AND stamp<? AND name NOT LIKE '%-overlay.png' AND name NOT LIKE '%_overlay.png' ORDER BY stamp,id",new String[]{""+start(year),""+start(year+1)})){
            int n=c.getCount(), use=Math.min(n,12);
            for(int i=0;i<use;i++){
                if(!c.moveToPosition((int)Math.round(i*(n-1.0)/Math.max(1,use-1))))continue;
                shots.add(new Recap.Shot(path(c.getString(0),false),c.getString(1),c.getLong(2)));
            }
        }
        return shots;
    }

    interface Status {boolean cancelled();void progress(String description);}
    final class Incoming implements Importer.Sink {
        final Status status;
        int added,dupes,missed,repaired,records,unknown;
        final Set<String> issues=new LinkedHashSet<>();
        Incoming(Status s){status=s;}
        public boolean cancelled(){return status.cancelled();}
        public void progress(String description){status.progress(description);}
        public void skipped(String reason){missed++;if(issues.size()<3)issues.add(reason);}
        public void date(String key,long timestamp)throws Exception{
            if(timestamp<=0||key==null||key.isEmpty())return;
            String ref=reference(key);
            records++;
            SQLiteDatabase sql=db();
            sql.beginTransaction();
            try{
                sql.execSQL("INSERT OR IGNORE INTO dates (ref,stamp) VALUES(?,?)",new Object[]{ref,timestamp});
                long resolved=match(ref);
                if(resolved!=timestamp){
                    sql.execSQL("UPDATE dates SET stamp=0 WHERE ref=?",new Object[]{ref});
                    sql.execSQL("UPDATE entry SET stamp=0,source=0 WHERE ref=? AND source=3",new Object[]{ref});
                }else{
                    ContentValues v=new ContentValues();v.put("stamp",timestamp);v.put("source",3);
                    repaired+=sql.update("entry",v,"ref=? AND source<3",new String[]{ref});
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        long match(String key){
            if(key.isEmpty())return 0;
            try(Cursor c=db().rawQuery("SELECT stamp FROM dates WHERE ref=?",new String[]{key})){
                return c.moveToFirst()?c.getLong(0):0;
            }
        }
        public void media(String name,String mime,long timestamp,InputStream input)throws Exception{
            if(cancelled())throw new InterruptedIOException();
            File tmp=File.createTempFile("ingest",".part",mediaDir);
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long count=0;
            try{
                long max=Math.min(2L<<30,new StatFs(mediaDir.getPath()).getAvailableBytes()-(24L<<20));
                try(FileOutputStream out=new FileOutputStream(tmp)){
                    byte[] buf=new byte[65536];int n;
                    while((n=input.read(buf))!=-1){
                        if(cancelled())throw new InterruptedIOException();
                        count+=n;
                        if(count>max)throw new IOException("Not enough free space for this copy, or it exceeds 2 GB.");
                        out.write(buf,0,n);digest.update(buf,0,n);
                    }
                    out.getFD().sync();
                }
                if(count==0){skipped("Empty file.");return;}
                String hash=hash(digest.digest()),ref=reference(Importer.key(name));
                long t=match(ref);int source=3;
                if(t<=0){
                    t=readDate(tmp,mime);source=2;
                    if(t<=0){t=Math.max(timestamp,0);source=t>0?1:0;}
                }
                try(Cursor c=db().rawQuery("SELECT id,source FROM entry WHERE digest=?",new String[]{hash})){
                    if(c.moveToFirst()){
                        dupes++;
                        if(source>c.getInt(1)){
                            ContentValues v=new ContentValues();v.put("stamp",t);v.put("source",source);v.put("ref",ref);
                            repaired+=db().update("entry",v,"digest=?",new String[]{hash});
                        }
                        return;
                    }
                }
                if(!readable(tmp,mime)){skipped("Unsupported or damaged media.");return;}
                ContentValues v=new ContentValues();v.put("name",name);v.put("ref",ref);v.put("digest",hash);
                v.put("mime",mime);v.put("stamp",t);v.put("bytes",count);v.put("source",source);
                File end=path(hash,false);
                if(!tmp.renameTo(end))throw new IOException("Could not save the imported file.");
                try{db().insertOrThrow("entry",null,v);}catch(Exception e){end.delete();throw e;}
                added++;if(t==0)unknown++;
                progress("Saved "+added+(added==1?" memory":" memories"));
            }finally{tmp.delete();}
        }
        JSONObject report()throws JSONException{
            return new JSONObject().put("added",added).put("duplicates",dupes).put("skipped",missed)
                .put("updated",repaired).put("records",records).put("reasons",new JSONArray(issues));
        }
    }
    static boolean readable(File file,String mime){
        if(mime.startsWith("video/")){
            try(FileInputStream in=new FileInputStream(file);MediaMetadataRetriever m=new MediaMetadataRetriever()){
                m.setDataSource(in.getFD());
                return "yes".equalsIgnoreCase(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
            }catch(Exception e){return false;}
        }
        BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.getAbsolutePath(),b);
        return b.outWidth>0&&b.outHeight>0;
    }
    static long readDate(File file,String mime){
        try{
            if(mime.startsWith("video/")){
                try(FileInputStream in=new FileInputStream(file);MediaMetadataRetriever m=new MediaMetadataRetriever()){
                    m.setDataSource(in.getFD());
                    String d=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);
                    if(d!=null&&d.length()>=15)return Math.max(0,LocalDateTime.parse(d.substring(0,15),DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss",Locale.US)).toInstant(ZoneOffset.UTC).toEpochMilli());
                }
            }else{
                ExifInterface ex=new ExifInterface(file.getPath());
                String d=ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                if(d!=null)return Math.max(0,LocalDateTime.parse(d,DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss",Locale.US)).toInstant(ZoneOffset.UTC).toEpochMilli());
            }
        }catch(Exception ignored){}
        return 0;
    }
}
