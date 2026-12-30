# Keep jsoup nodes & parsers intact if R8 is ever enabled
-keep public class org.jsoup.** { *; }
-dontwarn org.jsoup.**
