package free.rewind;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.*;
import android.content.pm.*;
import android.view.*;
import android.webkit.*;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowWebView;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33, 35})
public class LaunchTest {
    private static WebView web(View node) {
        if (node instanceof WebView) return (WebView) node;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView child = web(group.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }
    @Test public void launch() throws Exception {
        PackageInfo info = new PackageInfo();
        info.packageName = "com.android.webview";
        ShadowWebView.setCurrentWebViewPackage(info);
        Application app = RuntimeEnvironment.getApplication();
        assertEquals("free.rewind", app.getPackageName());
        Intent start = app.getPackageManager().getLaunchIntentForPackage("free.rewind");
        assertNotNull(start);
        assertEquals("free.rewind.MainActivity", start.getComponent().getClassName());
        assertTrue(app.getDrawable(app.getApplicationInfo().icon) instanceof android.graphics.drawable.AdaptiveIconDrawable);
        assertEquals(0, app.getApplicationInfo().flags & ApplicationInfo.FLAG_ALLOW_BACKUP);
        ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class, start).setup();
        try {
            MainActivity a = ctl.get();
            assertEquals("Rewind", a.getTitle().toString());
            WebView w = web(a.getWindow().getDecorView());
            assertNotNull(w);
            assertTrue(w.getUrl(), w.getUrl().endsWith("/index.html"));
            assertFalse(w.getSettings().getAllowFileAccess());
            assertTrue(w.getSettings().getJavaScriptEnabled());
            Object bridge = Shadows.shadowOf(w).getJavascriptInterface("Rewind");
            assertNotNull(bridge);
            java.lang.reflect.Method method = bridge.getClass().getMethod("query", String.class, String.class);
            JSONObject summary = new JSONObject((String)method.invoke(bridge, "summary", "{}"));
            assertEquals(summary.toString(), 0, summary.getInt("total"));
            for (String name : new String[]{"index.html", "style.css", "app.js", "art.js", "dm.ttf", "fraunces.ttf"}) {
                try (java.io.InputStream in = app.getAssets().open(name)) { assertTrue(in.read() >= 0); }
            }
            ctl.recreate();
            assertNotNull(web(ctl.get().getWindow().getDecorView()));
        } finally {
            ctl.pause().stop().destroy();
        }
    }
}
