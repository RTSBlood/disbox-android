# Disbox Android — R8 rules.
#
# The JS <-> native bridge uses WebViewCompat.addWebMessageListener with JSON strings and
# ArrayBuffer frames, so no class is reached by reflection or by WebView name lookup.
# Protocol models are parsed with android's built-in org.json, never by reflection.

# Defensive: should a @JavascriptInterface ever be added, keep it callable from JS.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# The WebMessageListener is invoked by the WebView provider through the androidx.webkit
# boundary interface; keep our implementation's callback intact.
-keep class io.github.rtsblood.disbox.bridge.ExtensionBridge {
    public void onPostMessage(...);
}

# Readable stack traces without shipping original file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
