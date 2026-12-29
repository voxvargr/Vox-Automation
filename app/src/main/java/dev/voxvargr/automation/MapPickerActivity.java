package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MapPickerActivity extends Activity {
    static final String EXTRA_KIND = "kind";
    static final String EXTRA_RADIUS_METERS = "radius_meters";

    private String selectedKind;
    private Button homeButton;
    private Button workButton;
    private Button quietButton;
    private EditText radiusInput;
    private TextView statusText;
    private TileMapView mapView;
    private Location currentLocation;
    private final AutomationEngine engine = new AutomationEngine();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        selectedKind = getIntent().getStringExtra(EXTRA_KIND);
        if (!Place.KIND_HOME.equals(selectedKind) && !Place.KIND_WORK.equals(selectedKind)
                && !Place.KIND_QUIET.equals(selectedKind)) {
            selectedKind = Place.KIND_WORK;
        }
        buildUi();
        seedMapCenter();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(18));
        root.setBackgroundColor(color("#111418"));
        setContentView(root);

        TextView title = text("Pick geofence", 24, "#F4F7F8", true);
        root.addView(title);

        statusText = text("", 13, "#BAC4CC", false);
        statusText.setPadding(0, dp(2), 0, dp(10));
        root.addView(statusText);
        root.addView(text("Pinch to zoom. Drag or tap to position the pin.", 13, "#BAC4CC", false));

        LinearLayout kindRow = new LinearLayout(this);
        kindRow.setOrientation(LinearLayout.HORIZONTAL);
        homeButton = button("Home", v -> setKind(Place.KIND_HOME));
        workButton = button("Work", v -> setKind(Place.KIND_WORK));
        quietButton = button("Quiet", v -> setKind(Place.KIND_QUIET));
        kindRow.addView(homeButton, weight());
        kindRow.addView(workButton, weight());
        kindRow.addView(quietButton, weight());
        root.addView(kindRow);

        mapView = new TileMapView(this);
        mapView.setPlaces(PlaceStore.load(this));
        mapView.setRadiusMeters(initialRadiusMeters());
        LinearLayout.LayoutParams mapParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
        );
        mapParams.setMargins(0, dp(10), 0, dp(10));
        root.addView(mapView, mapParams);

        LinearLayout controlRow = new LinearLayout(this);
        controlRow.setOrientation(LinearLayout.HORIZONTAL);
        controlRow.addView(button("Use current", v -> centerOnCurrentLocation(true)), weight());
        controlRow.addView(button("-", v -> mapView.zoomOut()), smallWeight());
        controlRow.addView(button("+", v -> mapView.zoomIn()), smallWeight());
        root.addView(controlRow);

        radiusInput = new EditText(this);
        radiusInput.setText(String.valueOf(Math.round(initialRadiusMeters())));
        radiusInput.setSingleLine(true);
        radiusInput.setTextColor(color("#F4F7F8"));
        radiusInput.setHintTextColor(color("#7E8A93"));
        radiusInput.setHint("Radius meters");
        radiusInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        radiusInput.setBackgroundColor(color("#2A3139"));
        radiusInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        radiusInput.setOnEditorActionListener((v, actionId, event) -> {
            mapView.setRadiusMeters(radiusMeters());
            updateStatus();
            return false;
        });
        root.addView(radiusInput, matchWrap());

        root.addView(button("Save pin", v -> saveSelectedPlace()));
        updateKindButtons();
        updateStatus();
    }

    private void seedMapCenter() {
        LocationManager manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (manager != null && hasLocationPermission()) {
            currentLocation = bestLastLocation(manager);
            if (currentLocation != null) {
                mapView.setCenter(currentLocation.getLatitude(), currentLocation.getLongitude(), 17);
                updateStatus();
            } else {
                centerOnFirstSavedPlace();
            }
            requestFreshLocation(manager, false);
            return;
        }
        centerOnFirstSavedPlace();
    }

    private void centerOnFirstSavedPlace() {
        for (Place place : PlaceStore.load(this)) {
            if (selectedKind.equals(place.kind)) {
                mapView.setCenter(place.latitude, place.longitude, 16);
                updateStatus();
                return;
            }
        }
        mapView.setCenter(0.0, 0.0, 2);
        updateStatus();
    }

    private void centerOnCurrentLocation(boolean forceFresh) {
        LocationManager manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (manager == null || !hasLocationPermission()) {
            Toast.makeText(this, "Location permission needed", Toast.LENGTH_SHORT).show();
            return;
        }
        Location last = bestLastLocation(manager);
        if (last != null) {
            currentLocation = last;
            mapView.setCenter(last.getLatitude(), last.getLongitude(), 17);
            updateStatus();
        }
        requestFreshLocation(manager, forceFresh);
    }

    private void requestFreshLocation(LocationManager manager, boolean showToast) {
        try {
            Criteria criteria = new Criteria();
            criteria.setAccuracy(Criteria.ACCURACY_FINE);
            manager.requestSingleUpdate(criteria, new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    currentLocation = location;
                    if (!mapView.userMoved()) {
                        mapView.setCenter(location.getLatitude(), location.getLongitude(), 17);
                    }
                    updateStatus();
                }

                @Override
                public void onProviderEnabled(String provider) {
                }

                @Override
                public void onProviderDisabled(String provider) {
                }

                @Override
                public void onStatusChanged(String provider, int status, Bundle extras) {
                }
            }, getMainLooper());
            if (showToast) {
                Toast.makeText(this, "Updating location", Toast.LENGTH_SHORT).show();
            }
        } catch (SecurityException e) {
            Toast.makeText(this, "Location permission needed", Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Toast.makeText(this, "Location update failed", Toast.LENGTH_SHORT).show();
        }
    }

    private Location bestLastLocation(LocationManager manager) {
        Location best = null;
        String[] providers = {
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
        };
        for (String provider : providers) {
            try {
                Location location = manager.getLastKnownLocation(provider);
                if (location != null && (best == null || location.getTime() > best.getTime())) {
                    best = location;
                }
            } catch (SecurityException ignored) {
            }
        }
        return best;
    }

    private void saveSelectedPlace() {
        float radius = radiusMeters();
        mapView.setRadiusMeters(radius);
        Place place = PlaceStore.add(this, selectedKind, mapView.centerLatitude(),
                mapView.centerLongitude(), radius, currentLocation);
        engine.registerPlaces(this);
        if (engine.placeTrackingNeeded(this)) {
            engine.startWorkLocationRefresh(this, "map place added");
        }
        engine.applyContextProfiles(this, "map place added");
        AutomationPrefs.log(this, "Added " + place.name + " from map picker.");
        Toast.makeText(this, place.name + " saved", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void setKind(String kind) {
        selectedKind = kind;
        updateKindButtons();
        updateStatus();
    }

    private void updateKindButtons() {
        setButtonAccent(homeButton, Place.KIND_HOME.equals(selectedKind));
        setButtonAccent(workButton, Place.KIND_WORK.equals(selectedKind));
        setButtonAccent(quietButton, Place.KIND_QUIET.equals(selectedKind));
    }

    private void updateStatus() {
        if (statusText == null || mapView == null) {
            return;
        }
        String kind = Place.kindLabel(selectedKind);
        String accuracy = currentLocation == null || !currentLocation.hasAccuracy()
                ? ""
                : "  current +/-" + Math.round(currentLocation.getAccuracy()) + "m";
        statusText.setText(kind + " pin  "
                + String.format(Locale.US, "%.5f, %.5f", mapView.centerLatitude(), mapView.centerLongitude())
                + "  " + Math.round(radiusMeters()) + "m"
                + accuracy);
    }

    private float initialRadiusMeters() {
        return Math.max(50f, Math.min(3000f, getIntent().getFloatExtra(EXTRA_RADIUS_METERS, 250f)));
    }

    private float radiusMeters() {
        if (radiusInput == null) {
            return initialRadiusMeters();
        }
        try {
            return Math.max(50f, Math.min(3000f, Float.parseFloat(radiusInput.getText().toString())));
        } catch (NumberFormatException e) {
            return 250f;
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(color("#111418"));
        button.setTextSize(13);
        button.setAllCaps(false);
        setButtonAccent(button, true);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = matchWrap();
        params.setMargins(dp(3), dp(5), dp(3), dp(5));
        button.setLayoutParams(params);
        return button;
    }

    private void setButtonAccent(Button button, boolean active) {
        if (button == null) {
            return;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color(active ? "#27D0A2" : "#33414A"));
        bg.setCornerRadius(dp(6));
        button.setTextColor(color(active ? "#111418" : "#F4F7F8"));
        button.setBackground(bg);
    }

    private TextView text(String value, int sp, String color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color(color));
        view.setIncludeFontPadding(true);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private LinearLayout.LayoutParams smallWeight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.35f);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private int color(String hex) {
        return Color.parseColor(hex);
    }

    private final class TileMapView extends View {
        private static final int TILE_SIZE = 256;
        private static final int MIN_ZOOM = 2;
        private static final int MAX_ZOOM = 19;
        private static final double EARTH_RADIUS_METERS = 6378137.0;
        private static final double MAX_LATITUDE = 85.05112878;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF tileRect = new RectF();
        private final int tapSlop;
        private final ScaleGestureDetector scaleDetector;
        private List<Place> places = new ArrayList<>();
        private double centerLatitude = 0.0;
        private double centerLongitude = 0.0;
        private double zoom = 16;
        private float radiusMeters = 250f;
        private float downX;
        private float downY;
        private float lastX;
        private float lastY;
        private float lastScaleFocusX;
        private float lastScaleFocusY;
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private boolean hadMultiTouch;
        private boolean movedDuringTouch;
        private boolean userMoved;

        TileMapView(Context context) {
            super(context);
            setBackgroundColor(color("#182028"));
            setContentDescription("Location map. Pinch to zoom, drag to move, or tap to center the pin.");
            tapSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            textPaint.setColor(color("#F4F7F8"));
            textPaint.setTextSize(dp(11));
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            scaleDetector = new ScaleGestureDetector(context,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                            lastScaleFocusX = detector.getFocusX();
                            lastScaleFocusY = detector.getFocusY();
                            movedDuringTouch = true;
                            userMoved = true;
                            return true;
                        }

                        @Override public boolean onScale(ScaleGestureDetector detector) {
                            double factor = detector.getScaleFactor();
                            if (!Double.isFinite(factor) || factor <= 0) return false;
                            double nextZoom = clamp(zoom + Math.log(factor) / Math.log(2),
                                    MIN_ZOOM, MAX_ZOOM);
                            // Keep the geographic point between the fingers under their current
                            // midpoint, including a moving midpoint or a clamped zoom boundary.
                            double ratio = Math.pow(2, nextZoom - zoom);
                            double centerX = (lonToPixelX(centerLongitude, zoom)
                                    + lastScaleFocusX - getWidth() / 2.0) * ratio
                                    - detector.getFocusX() + getWidth() / 2.0;
                            double centerY = (latToPixelY(centerLatitude, zoom)
                                    + lastScaleFocusY - getHeight() / 2.0) * ratio
                                    - detector.getFocusY() + getHeight() / 2.0;
                            zoom = nextZoom;
                            setCenter(pixelYToLat(centerY, zoom), pixelXToLon(centerX, zoom));
                            lastScaleFocusX = detector.getFocusX();
                            lastScaleFocusY = detector.getFocusY();
                            updateStatus();
                            return true;
                        }
                    });
            scaleDetector.setQuickScaleEnabled(false);
            scaleDetector.setStylusScaleEnabled(false);
        }

        void setPlaces(List<Place> places) {
            this.places = places == null ? new ArrayList<>() : new ArrayList<>(places);
            invalidate();
        }

        void setCenter(double latitude, double longitude, int zoom) {
            this.zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
            setCenter(latitude, longitude);
        }

        void setCenter(double latitude, double longitude) {
            centerLatitude = clamp(latitude, -MAX_LATITUDE, MAX_LATITUDE);
            centerLongitude = wrapLongitude(longitude);
            invalidate();
        }

        void setRadiusMeters(float radiusMeters) {
            this.radiusMeters = Math.max(50f, Math.min(3000f, radiusMeters));
            invalidate();
        }

        void zoomIn() {
            zoom = Math.min(MAX_ZOOM, zoom + 1);
            userMoved = true;
            invalidate();
        }

        void zoomOut() {
            zoom = Math.max(MIN_ZOOM, zoom - 1);
            userMoved = true;
            invalidate();
        }

        boolean userMoved() {
            return userMoved;
        }

        double centerLatitude() {
            return centerLatitude;
        }

        double centerLongitude() {
            return centerLongitude;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) {
                return;
            }
            drawTiles(canvas, width, height);
            drawRadius(canvas, width, height);
            drawPlaceMarkers(canvas, width, height);
            drawCenterPin(canvas, width, height);
            paint.setColor(color("#CC111418"));
            canvas.drawRect(dp(8), height - dp(28), dp(118), height - dp(8), paint);
            textPaint.setColor(color("#DDE7EA"));
            canvas.drawText("OpenStreetMap", dp(12), height - dp(14), textPaint);
        }

        private void drawTiles(Canvas canvas, int width, int height) {
            int tileZoom = (int) Math.floor(zoom);
            double scale = Math.pow(2, zoom - tileZoom);
            double centerX = lonToPixelX(centerLongitude, tileZoom);
            double centerY = latToPixelY(centerLatitude, tileZoom);
            double left = centerX - width / (2.0 * scale);
            double top = centerY - height / (2.0 * scale);
            int minTileX = (int) Math.floor(left / TILE_SIZE) - 1;
            int maxTileX = (int) Math.floor((left + width / scale) / TILE_SIZE) + 1;
            int minTileY = (int) Math.floor(top / TILE_SIZE) - 1;
            int maxTileY = (int) Math.floor((top + height / scale) / TILE_SIZE) + 1;
            int tileCount = 1 << tileZoom;
            paint.setStrokeWidth(1f);
            for (int tileX = minTileX; tileX <= maxTileX; tileX++) {
                int wrappedX = wrapTile(tileX, tileCount);
                for (int tileY = minTileY; tileY <= maxTileY; tileY++) {
                    if (tileY < 0 || tileY >= tileCount) {
                        continue;
                    }
                    tileRect.set((float) ((tileX * TILE_SIZE - left) * scale),
                            (float) ((tileY * TILE_SIZE - top) * scale),
                            (float) (((tileX + 1) * TILE_SIZE - left) * scale),
                            (float) (((tileY + 1) * TILE_SIZE - top) * scale));
                    String key = tileZoom + "/" + wrappedX + "/" + tileY;
                    Bitmap bitmap = TileStore.bitmap(key);
                    if (bitmap != null) {
                        canvas.drawBitmap(bitmap, null, tileRect, bitmapPaint);
                    } else {
                        paint.setStyle(Paint.Style.FILL);
                        paint.setColor(color("#202A31"));
                        canvas.drawRect(tileRect, paint);
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setColor(color("#34414A"));
                        canvas.drawRect(tileRect, paint);
                        TileStore.request(key, tileZoom, wrappedX, tileY, this);
                    }
                }
            }
        }

        private void drawRadius(Canvas canvas, int width, int height) {
            float centerX = width / 2f;
            float centerY = height / 2f;
            float radiusPx = (float) (radiusMeters / metersPerPixel(centerLatitude, zoom));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color("#3327D0A2"));
            canvas.drawCircle(centerX, centerY, radiusPx, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(color("#CC27D0A2"));
            canvas.drawCircle(centerX, centerY, radiusPx, paint);
        }

        private void drawPlaceMarkers(Canvas canvas, int width, int height) {
            double centerX = lonToPixelX(centerLongitude, zoom);
            double centerY = latToPixelY(centerLatitude, zoom);
            double left = centerX - width / 2.0;
            double top = centerY - height / 2.0;
            for (Place place : places) {
                if (!place.enabled) {
                    continue;
                }
                float x = (float) (lonToPixelX(place.longitude, zoom) - left);
                float y = (float) (latToPixelY(place.latitude, zoom) - top);
                if (x < -dp(24) || x > width + dp(24) || y < -dp(24) || y > height + dp(24)) {
                    continue;
                }
                boolean home = Place.KIND_HOME.equals(place.kind);
                boolean quiet = Place.KIND_QUIET.equals(place.kind);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(color(home ? "#4CA6FF" : quiet ? "#B8A0FF" : "#FFC857"));
                canvas.drawCircle(x, y, dp(9), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(color("#111418"));
                canvas.drawCircle(x, y, dp(9), paint);
                textPaint.setColor(color("#111418"));
                textPaint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(home ? "H" : quiet ? "Q" : "W", x, y + dp(4), textPaint);
                textPaint.setTextAlign(Paint.Align.LEFT);
            }
        }

        private void drawCenterPin(Canvas canvas, int width, int height) {
            float x = width / 2f;
            float y = height / 2f;
            Path pin = new Path();
            pin.moveTo(x, y + dp(26));
            pin.cubicTo(x - dp(20), y + dp(2), x - dp(18), y - dp(28), x, y - dp(32));
            pin.cubicTo(x + dp(18), y - dp(28), x + dp(20), y + dp(2), x, y + dp(26));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color("#E927D0A2"));
            canvas.drawPath(pin, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(color("#111418"));
            canvas.drawPath(pin, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color("#111418"));
            canvas.drawCircle(x, y - dp(10), dp(6), paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            scaleDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    disallowParentIntercept(true);
                    activePointerId = event.getPointerId(0);
                    downX = event.getX();
                    downY = event.getY();
                    lastX = downX;
                    lastY = downY;
                    movedDuringTouch = false;
                    hadMultiTouch = false;
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    hadMultiTouch = true;
                    movedDuringTouch = true;
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    // Rebase the drag onto a surviving finger; pointer indices can change when
                    // either finger is lifted, so never carry pointer-zero coordinates forward.
                    int lifted = event.getActionIndex();
                    int activeIndex = event.findPointerIndex(activePointerId);
                    if (activeIndex < 0 || activeIndex == lifted) {
                        activeIndex = lifted == 0 ? 1 : 0;
                        activePointerId = event.getPointerId(activeIndex);
                    }
                    lastX = event.getX(activeIndex);
                    lastY = event.getY(activeIndex);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                        int index = event.findPointerIndex(activePointerId);
                        if (index < 0) return true;
                        float x = event.getX(index);
                        float y = event.getY(index);
                        float dx = x - lastX;
                        float dy = y - lastY;
                        if (Math.abs(x - downX) > tapSlop || Math.abs(y - downY) > tapSlop) {
                            movedDuringTouch = true;
                        }
                        moveBy(dx, dy);
                        lastX = x;
                        lastY = y;
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!hadMultiTouch && !movedDuringTouch) {
                        centerAt(event.getX(), event.getY());
                        performClick();
                    }
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    disallowParentIntercept(false);
                    updateStatus();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    movedDuringTouch = true;
                    disallowParentIntercept(false);
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }

        private void disallowParentIntercept(boolean disallow) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(disallow);
        }

        private void moveBy(float dx, float dy) {
            double centerX = lonToPixelX(centerLongitude, zoom) - dx;
            double centerY = latToPixelY(centerLatitude, zoom) - dy;
            setCenter(pixelYToLat(centerY, zoom), pixelXToLon(centerX, zoom));
            userMoved = true;
            updateStatus();
        }

        private void centerAt(float x, float y) {
            double centerX = lonToPixelX(centerLongitude, zoom);
            double centerY = latToPixelY(centerLatitude, zoom);
            double targetX = centerX - getWidth() / 2.0 + x;
            double targetY = centerY - getHeight() / 2.0 + y;
            setCenter(pixelYToLat(targetY, zoom), pixelXToLon(targetX, zoom));
            userMoved = true;
        }

        private double lonToPixelX(double lon, double zoom) {
            double tiles = Math.pow(2, zoom);
            return ((wrapLongitude(lon) + 180.0) / 360.0) * tiles * TILE_SIZE;
        }

        private double latToPixelY(double lat, double zoom) {
            double safeLat = clamp(lat, -MAX_LATITUDE, MAX_LATITUDE);
            double latRad = Math.toRadians(safeLat);
            double tiles = Math.pow(2, zoom);
            return (1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI)
                    / 2.0 * tiles * TILE_SIZE;
        }

        private double pixelXToLon(double x, double zoom) {
            double tiles = Math.pow(2, zoom);
            return wrapLongitude(x / (tiles * TILE_SIZE) * 360.0 - 180.0);
        }

        private double pixelYToLat(double y, double zoom) {
            double tiles = Math.pow(2, zoom);
            double mercator = Math.PI - 2.0 * Math.PI * y / (tiles * TILE_SIZE);
            return Math.toDegrees(Math.atan(Math.sinh(mercator)));
        }

        private double metersPerPixel(double lat, double zoom) {
            return Math.cos(Math.toRadians(lat)) * 2.0 * Math.PI * EARTH_RADIUS_METERS
                    / (TILE_SIZE * Math.pow(2, zoom));
        }

        private double clamp(double value, double min, double max) {
            return Math.max(min, Math.min(max, value));
        }

        private double wrapLongitude(double lon) {
            double wrapped = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
            return wrapped == -180.0 ? 180.0 : wrapped;
        }

        private int wrapTile(int tile, int tileCount) {
            return ((tile % tileCount) + tileCount) % tileCount;
        }
    }

    private static final class TileStore {
        private static final LruCache<String, Bitmap> CACHE = new LruCache<>(80);
        private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(3);
        private static final Handler MAIN = new Handler(Looper.getMainLooper());
        private static final Set<String> PENDING = Collections.synchronizedSet(new HashSet<>());
        private static final Set<String> FAILED = Collections.synchronizedSet(new HashSet<>());

        private TileStore() {
        }

        static Bitmap bitmap(String key) {
            return CACHE.get(key);
        }

        static void request(String key, int zoom, int x, int y, View view) {
            if (CACHE.get(key) != null || FAILED.contains(key) || !PENDING.add(key)) {
                return;
            }
            EXECUTOR.execute(() -> {
                Bitmap bitmap = download(zoom, x, y);
                if (bitmap != null) {
                    CACHE.put(key, bitmap);
                } else {
                    FAILED.add(key);
                }
                PENDING.remove(key);
                MAIN.post(view::invalidate);
            });
        }

        private static Bitmap download(int zoom, int x, int y) {
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://tile.openstreetmap.org/" + zoom + "/" + x + "/" + y + ".png");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(4000);
                connection.setReadTimeout(5000);
                connection.setRequestProperty("User-Agent", "VoxAutomation/0.1 (dev.voxvargr.automation)");
                try (InputStream stream = connection.getInputStream()) {
                    return BitmapFactory.decodeStream(stream);
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }
}
