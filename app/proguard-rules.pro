# 정식(release) 빌드에서 R8이 쓰지 않는 코드를 지울 때 지키는 규칙.
# 앱 코드는 리플렉션을 쓰지 않는다(JSON은 org.json으로 직접 읽음). 라이브러리 규칙만 둔다.

# MediaPipe 얼굴 가리기: 네이티브 코드가 클래스와 protobuf 메시지를 이름으로 찾는다.
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.mediapipe.**
-dontwarn com.google.protobuf.**
-dontwarn javax.annotation.**
-dontwarn com.google.auto.value.**
# MediaPipe 안에 들어 있는 빌드용 코드 생성기(javapoet)가 컴파일러 클래스를 가리킨다. 폰에서는 실행되지 않는다.
-dontwarn javax.lang.model.**

# 크래시 기록에서 줄 번호를 읽을 수 있게 남긴다.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
