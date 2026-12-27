package free.rewind;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.RuntimeEnvironment;
import android.content.*;
import android.database.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.net.Uri;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=33, manifest=Config.NONE)
public class ImportRobo {
    @Test public void testImports() throws Exception { ImportTest.main(new String[0]); }
    static final String ID="abcde";
    static final String IMG="2020-01-01_"+ID+"-main.png";
    static final String JSON="memories_history.json";
    final class Provider extends ContentProvider {
        public boolean onCreate(){return true;}
        public String getType(Uri uri){return null;}
        public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
        public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
        public int update(Uri uri,ContentValues v,String where,String[] args){throw new AssertionError();}
        public Cursor query(Uri u,String[] cols,String where,String[] args,String sort) {
            MatrixCursor c=new MatrixCursor(cols);
            if ("children".equals(u.getLastPathSegment())) {
                if (u.toString().contains("document/main")) {
                    c.addRow(new Object[]{"folder","memories",Document.MIME_TYPE_DIR});
                    c.addRow(new Object[]{"junk","unrelated.json","application/json"});
                } else {
                    c.addRow(new Object[]{"main","main",Document.MIME_TYPE_DIR});
                    c.addRow(new Object[]{"pic",IMG,"image/png"});
                    c.addRow(new Object[]{"json",JSON,"application/json"});
                }
            } else c.addRow(new Object[]{"json".equals(u.getLastPathSegment())?JSON:IMG});
            return c;
        }
    }
    @Test public void providerAndDatabase() throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        ShadowContentResolver.registerProviderInternal("test",new Provider());
        Uri folder=DocumentsContract.buildTreeDocumentUri("test","main");
        Uri img=DocumentsContract.buildDocumentUriUsingTree(folder,"pic");
        Uri json=DocumentsContract.buildDocumentUriUsingTree(folder,"json");
        ShadowContentResolver resolver=shadowOf(ctx.getContentResolver());
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
        resolver.registerInputStreamSupplier(img,()->new ByteArrayInputStream(png));
        String metadata="{\"Saved Media\":[{\"Date\":\"2019-12-31 18:22:07 UTC\",\"Download Link\":\"https://example.invalid/?mid=abcde\"}]}";
        resolver.registerInputStreamSupplier(json,()->new ByteArrayInputStream(metadata.getBytes()));
        try(Archive db=new Archive(ctx)){
            org.robolectric.shadows.ShadowStatFs.registerStats(db.mediaDir,1000000,999999,999998);
            Archive.Status status=new Archive.Status(){public boolean cancelled(){return false;}public void progress(String text){}};
            Archive.Incoming sink=db.new Incoming(status);
            List<Uri> uris=Importer.scanTree(ctx,folder,sink);
            assertEquals(Arrays.asList(img,json),uris);
            Importer.run(ctx,Collections.singletonList(img),sink);
            assertEquals(sink.issues.toString(),1,sink.added);
            assertEquals(MemoryDates.fromName(IMG),db.get(1).t);
            Archive.Incoming history=db.new Incoming(status);
            Importer.run(ctx,Collections.singletonList(json),history);
            assertEquals(history.issues.toString(),1,history.repaired);
            assertEquals(MemoryDates.utc("2019-12-31 18:22:07 UTC"),db.get(1).t);
            assertEquals(3,db.get(1).source);
            Archive.Incoming again=db.new Incoming(status);
            Importer.run(ctx,uris,again);
            assertEquals(1,again.dupes);
            assertEquals(0,again.added);
            assertEquals(0,again.missed);
            Importer.run(ctx,Collections.singletonList(Uri.parse("https://example.invalid/never")),again);
            assertEquals(1,again.missed);
        }
    }
}
