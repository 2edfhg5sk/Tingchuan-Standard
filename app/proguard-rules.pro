-keepattributes Signature,InnerClasses,EnclosingMethod
-keep class org.jaudiotagger.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class btm.m.auraplayer.rear.RearScreenShellService { *; }
-keep class btm.m.auraplayer.audio.usb.UsbAudioStream { *; }

# Desktop AWT/ImageIO/Swing references inside jaudiotagger unused on Android
-dontwarn java.awt.Graphics2D
-dontwarn java.awt.Image
-dontwarn java.awt.geom.AffineTransform
-dontwarn java.awt.image.BufferedImage
-dontwarn java.awt.image.ImageObserver
-dontwarn java.awt.image.RenderedImage
-dontwarn javax.imageio.ImageIO
-dontwarn javax.imageio.ImageWriter
-dontwarn javax.imageio.stream.ImageInputStream
-dontwarn javax.imageio.stream.ImageOutputStream
-dontwarn javax.swing.filechooser.FileFilter
-dontwarn sun.security.action.GetPropertyAction

-dontwarn com.materialkolor.scheme.DynamicScheme
-dontwarn com.materialkolor.scheme.DynamicScheme$Platform

# Source runtime reflection boundary. Keep entry signatures, allow R8 to rename all symbols.
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceController {
    public static *** Companion;
    public *** importScript(...);
    public *** getTester(...);
    public *** getStore(...);
    public *** playbackFor(...);
    public *** getDownloader(...);
    public *** state(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceController$Companion {
    public *** get(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceRecord {
    public *** getId(...);
    public *** getLastError(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceState {
    public *** isEnabled(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceStore {
    public *** readScript(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceRuntime {
    public *** resolveWithSource(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.ResolvedMusicUrl {
    public *** getUrl(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicQuality {
    public static *** K128;
}
-keep,allowobfuscation class btm.m.auraplayer.data.FusionScript {
    public static *** INSTANCE;
    public *** installCode(...);
    public *** sources(...);
    public *** probeCapabilities$app(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.FusionScript$Source {
    public *** getKey(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.FusionScript$ImportResult {
    public *** getEnabled(...);
    public *** getDuplicate(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.SourceNetwork {
    public static *** INSTANCE;
    public *** fetch(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.SourceNetwork$Entry {
    public *** getCode(...);
    public *** getName(...);
    public *** getUrl(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.SourceNetwork$Result {
    public *** getEntries(...);
}
-keep,allowobfuscation class btm.m.auraplayer.data.MusicSourceLog {
    public static *** INSTANCE;
    public *** init(...);
    public *** read(...);
}
-keep,allowobfuscation class btm.m.auraplayer.ui.DiagnosticArchive {
    public static *** INSTANCE;
    public *** collect(...);
}
-keep,allowobfuscation class btm.m.auraplayer.ui.DiagnosticsKt {
    public *** writeDiagnosticZip(...);
}
-keep,allowobfuscation interface kotlin.coroutines.Continuation {
    public *** getContext(...);
    public *** resumeWith(...);
}
-keep,allowobfuscation class kotlin.coroutines.EmptyCoroutineContext {
    public static *** INSTANCE;
}
-keep,allowobfuscation interface kotlin.jvm.functions.Function0 {
    public *** invoke(...);
}
-keep,allowobfuscation class kotlin.Unit {
    public static *** INSTANCE;
}
-keep,allowobfuscation class kotlin.coroutines.intrinsics.CoroutineSingletons {
    public static *** COROUTINE_SUSPENDED;
}
