# Reglas de R8/ProGuard para el release.
#
# El release va con minify + shrinkResources activados (ver
# app/build.gradle.kts).
#
# En esta app no hay serialización por reflection: el mapeo hacia Firestore es
# manual (RemoteProductDataSource.toDto) y Moshi está declarado pero no se
# usa. Firebase, ML Kit, Room, DataStore y el SDK de Cloudinary traen sus
# propias consumer rules, así que acá solo va lo que R8 no puede inferir.

# Las anotaciones se leen por reflection en varios puntos (Room, Firebase,
# AndroidX). Sin esto, R8 puede borrar anotaciones que hacen falta.
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault

# Los métodos nativos tienen que conservar el nombre: el location SDK los
# busca por nombre a través de JNI, y si R8 los ofusca el cliente de
# ubicación falla en runtime con un release minificado. El SDK no trae
# consumer rules, así que la regla va acá.
-keepclasseswithmembernames class * {
    native <methods>;
}

# No borrar métodos anotados con androidx: los frameworks los buscan por
# reflexión en runtime.
-keepclassmembers class * {
    @androidx.annotation.* <methods>;
}

# Nombres de archivo y números de línea, para poder leer los stack traces de
# las crash reports de un release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Cloudinary resuelve sus UploadStrategy por nombre de clase. El SDK ya trae
# esta consumer rule; la repetimos para no depender de eso.
-keep class com.cloudinary.android.**Strategy { *; }

# El módulo de descarga de imágenes de Cloudinary trae estrategias para Glide
# y Picasso, que son opcionales: la app sube imágenes y las carga con Coil.
# Esos artefactos no están en el classpath, así que se silencian.
-dontwarn com.bumptech.glide.**
-dontwarn com.squareup.picasso.**

# El DTO del catálogo se arma a mano, pero si alguna vez se usa el mapeo
# reflectivo de Firestore (toObject/fromObject), un rename de campo por R8
# cambiaría la clave del documento en la nube.
-keep class com.rodrip.precioslocales.comparador.data.remote.RemoteProductDto { *; }
