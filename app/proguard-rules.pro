# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Keep line numbers so the stack traces of the minified release build can be decoded with the
# mapping file of the same build (app/build/outputs/mapping/release/mapping.txt, which CI keeps as
# the "release-mapping" artifact). The source file name is replaced by "SourceFile" on purpose: the
# line numbers are enough to retrace, and the original file names are not shipped in the APK.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
