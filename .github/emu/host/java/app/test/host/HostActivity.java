package app.test.host;
import android.app.Activity;
import android.appwidget.*;
import android.content.*;
import android.os.Bundle;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.util.*;
/** A home screen with both widgets on it. */
public class HostActivity extends Activity {
  AppWidgetHost host;
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    host = new AppWidgetHost(getApplicationContext(), 7);
    AppWidgetManager m = AppWidgetManager.getInstance(this);
    SharedPreferences p = getSharedPreferences("w", 0);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(0, 160, 0, 0);
    root.setBackgroundColor(0xff335577);
    float d = getResources().getDisplayMetrics().density;
    String[] names = {"tachiyomi.presentation.widget.garasu.ContinueReadingWidgetReceiver", "tachiyomi.presentation.widget.UpdatesGridGlanceReceiver"};
    for (String n : names) {
      int id = p.getInt(n, 0);
      if (id == 0) {
        id = host.allocateAppWidgetId();
        boolean ok = m.bindAppWidgetIdIfAllowed(id, new ComponentName("app.garasu.beta", n));
        Log.i("HOST", "bound " + n + " " + id + " " + ok);
        if (!ok) continue;
        p.edit().putInt(n, id).commit();
      }
      AppWidgetHostView v = host.createView(getApplicationContext(), id, m.getAppWidgetInfo(id));
      v.updateAppWidgetSize(new Bundle(), Arrays.asList(new SizeF(390, 300)));
      root.addView(v, new LinearLayout.LayoutParams((int) (390 * d), (int) (300 * d)));
    }
    setContentView(root);
  }
  @Override protected void onStart() { super.onStart(); host.startListening(); }
  @Override protected void onStop() { super.onStop(); host.stopListening(); }
}
