package com.offerpk.musicdownloader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Minimal instrumentation runner for the v3.35 proof harness,
 * written in plain Java on purpose.
 *
 * Two shrinker traps forced this shape, both seen in CI:
 * AndroidJUnitRunner calls androidx.tracing.Trace.endSection(),
 * which the R8-shrunk release APK does not carry; and any Kotlin
 * stdlib call the app itself does not use (substringBefore was
 * the first) is likewise shrunk out of the published v3.34 the
 * seed phase runs against. Plain Java + the app's own classes
 * only, so nothing the harness touches can be missing.
 */
public class ProofRunner extends Instrumentation {

    /** Target-app context handed to the proof tests. */
    public static Context targetAppContext;

    private Bundle args;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments;
        targetAppContext = getTargetContext();
        start();
    }

    @Override
    public void onStart() {
        String spec = args == null ? "" : args.getString("class", "");
        int hash = spec.indexOf('#');
        String className = hash < 0 ? spec : spec.substring(0, hash);
        String methodName = hash < 0 ? "" : spec.substring(hash + 1);
        Bundle result = new Bundle();
        try {
            Class<?> clazz = Class.forName(className);
            Object instance = clazz.getDeclaredConstructor().newInstance();
            Method method = clazz.getMethod(methodName);
            method.invoke(instance);
            result.putString("stream", "\nOK (1 test) " + methodName + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable t) {
            Throwable cause = t;
            if (t instanceof InvocationTargetException
                    && ((InvocationTargetException) t).getCause() != null) {
                cause = ((InvocationTargetException) t).getCause();
            }
            StringWriter sw = new StringWriter();
            cause.printStackTrace(new PrintWriter(sw));
            result.putString(
                    "stream", "\nFAILURES!!! " + methodName + "\n" + sw + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
