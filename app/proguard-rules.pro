# The page (assets/index.html) calls the Bridge's methods by name through
# window.Android: R8 must keep them and their names.
-keepattributes JavascriptInterface
-keepclassmembers class com.moecus.threader.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes SourceFile,LineNumberTable
