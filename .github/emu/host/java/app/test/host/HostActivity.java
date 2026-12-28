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
    root.setPadding(0, 130, 0, 0);
    root.setBackgroundColor(0xff335577);
    float d = getResources().getDisplayMetrics().density;
    String c = "tachiyomi.presentation.widget.garasu.ContinueReadingWidgetReceiver", n5 = "tachiyomi.presentation.widget.UpdatesGridGlanceReceiver";
    String[] names = {c, c, n5};
    int[] heights = {330, 90, 300};
    for (int i = 0; i < 3; i++) {
      String n = names[i];
      int id = p.getInt("w" + i, 0);
      if (id == 0) {
        id = host.allocateAppWidgetId();
        boolean ok = m.bindAppWidgetIdIfAllowed(id, new ComponentName("app.garasu.beta", n));
        Log.i("HOST", "bound " + n + " " + id + " " + ok);
        if (!ok) continue;
        p.edit().putInt("w" + i, id).commit();
      }
      AppWidgetHostView v = host.createView(getApplicationContext(), id, m.getAppWidgetInfo(id));
      v.updateAppWidgetSize(new Bundle(), Arrays.asList(new SizeF(400, heights[i])));
      LinearLayout.LayoutParams l = new LinearLayout.LayoutParams((int) (400 * d), (int) (heights[i] * d));
      l.topMargin = (int) (6 * d);
      root.addView(v, l);
    }
    setContentView(root);
  }
  @Override protected void onStart() { super.onStart(); host.startListening(); }
  @Override protected void onStop() { super.onStop(); host.stopListening(); }
}
