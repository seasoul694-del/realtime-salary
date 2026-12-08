# 应用混淆与压缩规则。M7 起 release 构建开启 R8 minify 与 shrinkResources。
#
# kotlinx.serialization 官方规则（rules/common.pro），账本与自检记录的 @Serializable 类
# 在运行时依赖 Companion 字段与 serializer() 方法，必须保留，否则反序列化会抛异常。
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    static ** Companion;
}

-if @kotlinx.serialization.internal.NamedCompanion class *
-keepclassmembers class * {
    static <1> *;
}

-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

-keepattributes RuntimeVisibleAnnotations,AnnotationDefault

-dontnote kotlinx.serialization.**
-dontwarn kotlinx.serialization.internal.ClassValueReferences

-keepclassmembers public class **$$serializer {
    private ** descriptor;
}

# 保留崩溃栈所需行号，便于真机反馈定位。
-keepattributes SourceFile,LineNumberTable
