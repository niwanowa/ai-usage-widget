# Glance はタップで動く部品を、クラス名と引数なしのコンストラクターで作る。
# Glance に付いている設定はクラスしか残さず、コンストラクターが消えてタップが効かなくなる
-keepclassmembers class * implements androidx.glance.appwidget.action.ActionCallback {
    <init>();
}
