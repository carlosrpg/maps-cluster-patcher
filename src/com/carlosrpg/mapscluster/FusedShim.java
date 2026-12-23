package com.carlosrpg.mapscluster;

import android.app.Application;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps' position without Google's location service. Outside a route Maps takes its position ("your location", the
 * blue dot) only from Play services' fused location client, and the microG builds for patched apps (ReVanced GmsCore,
 * MicroG RE) have no location service: the request is accepted and never answered, so the dot goes stale and a
 * route from "your location" is never found. tools/microg.py makes the client's requestLocationUpdates and
 * removeLocationUpdates tell this class about each callback; every callback asked for is fed from the device's own
 * GPS, in the shape Play services would deliver (a LocationResult, or a Location for a LocationListener).
 */
public final class FusedShim {
    private static final String TAG = "MapsLocation";
    private static final String RESULT = "com.google.android.gms.location.LocationResult";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Callback -> the method that takes its fix. */
    private static final Map<Object, Method> CALLBACKS = new ConcurrentHashMap<>();
    private static Constructor<?> newResult;
    private static boolean listening;

    private FusedShim() {}

    /** From the fused client's requestLocationUpdates: [callback] is a LocationCallback or a LocationListener. */
    public static void start(final Object callback) {
        if (callback == null) return;
        MAIN.post(new Runnable() {
            @Override public void run() {
                try {
                    Method deliver = deliverMethod(callback.getClass());
                    if (deliver == null) { Log.w(TAG, "a callback of an unknown shape: " + callback.getClass().getName()); return; }
                    boolean first = CALLBACKS.isEmpty();
                    CALLBACKS.put(callback, deliver);
                    LocationManager manager = (LocationManager) app().getSystemService(Context.LOCATION_SERVICE);
                    if (!listening) {
                        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, GPS, Looper.getMainLooper());
                        listening = true;
                        Log.i(TAG, "feeding Maps' location requests from GPS");
                    }
                    Location last = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                    if (last != null) deliver(callback, deliver, last);   // a new request gets the position at once
                    if (first) Log.i(TAG, "first location request");
                } catch (Throwable t) {   // no permission yet, no GPS provider: Maps stays as it was
                    Log.w(TAG, "GPS not available for Maps' location requests", t);
                }
            }
        });
    }

    /** From the fused client's removeLocationUpdates. */
    public static void stop(final Object callback) {
        if (callback == null) return;
        MAIN.post(new Runnable() {
            @Override public void run() {
                CALLBACKS.remove(callback);
                if (!CALLBACKS.isEmpty() || !listening) return;
                try {
                    ((LocationManager) app().getSystemService(Context.LOCATION_SERVICE)).removeUpdates(GPS);
                } catch (Throwable t) {
                    Log.w(TAG, "could not stop GPS updates", t);
                }
                listening = false;
            }
        });
    }

    private static final LocationListener GPS = new LocationListener() {
        @Override public void onLocationChanged(Location location) {
            for (Map.Entry<Object, Method> e : CALLBACKS.entrySet()) deliver(e.getKey(), e.getValue(), location);
        }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
    };

    private static void deliver(Object callback, Method method, Location location) {
        try {
            Object arg = location;
            if (method.getParameterTypes()[0] != Location.class) {
                if (newResult == null) newResult = Class.forName(RESULT).getConstructor(List.class);
                arg = newResult.newInstance(Collections.singletonList(location));
            }
            method.invoke(callback, arg);
        } catch (Throwable t) {
            Log.w(TAG, "a location callback failed; dropping it", t);
            CALLBACKS.remove(callback);
        }
    }

    /** The callback's method that takes a fix: one argument, a LocationResult (LocationCallback) or a Location. */
    private static Method deliverMethod(Class<?> type) {
        Method location = null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || m.getReturnType() != void.class) continue;
                if (p[0].getName().equals(RESULT)) { m.setAccessible(true); return m; }
                if (p[0] == Location.class && location == null) { m.setAccessible(true); location = m; }
            }
        }
        return location;
    }

    private static Application app() throws Exception {
        return (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
    }
}
