package no.aura.box

enum class NavigationDesign(val label: String) {
    TextAndIcons("Text + icon"), TextOnly("Text only"), IconsOnly("Icons only"),
}

enum class AuraAmpWidgetDesign(val label: String) {
    Widescreen("16:9"), InfoCards("Info cards"),
}
