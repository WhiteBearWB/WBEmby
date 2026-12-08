# ass-media 0.5.1 的 AssMatroskaExtractor 在静态块里按**字段名**反射读 media3 的 MatroskaExtractor。
# 名字被 R8 改掉就是 NoSuchFieldException -> ExceptionInInitializerError：内嵌 ASS 会静默退回 SsaParser
# （debug 正常、release 不正常的典型症状），所以这两个名字必须原样留在 release 包里。
#
# 依据（ass-media-0.5.1.aar 字节码，extractor/AssMatroskaExtractor 的 <clinit>）：
#   MatroskaExtractor.class.getDeclaredField("extractorOutput")
#   MatroskaExtractor.class.getDeclaredField("subtitleSample")
# 库自己的 aar 带了一个空的 proguard.txt，没有替我们兜这一层。
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    *** extractorOutput;
    *** subtitleSample;
}
