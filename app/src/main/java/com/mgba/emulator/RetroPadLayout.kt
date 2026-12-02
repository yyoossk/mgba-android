package com.mgba.emulator

/**
 * RetroArch の標準の画面ボタン（neo-retropad）の配置。
 *   座標は libretro/common-overlays の gamepads/neo-retropad/neo-retropad.cfg（横：landscape-digital、縦：portrait-digital）から。
 *   画像（res/drawable-nodpi/ra_*.png）も同じところのもの（CC-BY 4.0、作者 libretro）。
 *   (x, y) はボタンの中心、(w, h) は半分の幅・高さ。どれも overlay の縦横比の枠に対する割合
 */
object RetroPadLayout {
    class Item(val id: String, val image: String, val x: Float, val y: Float, val w: Float, val h: Float)

    /** 横画面の overlay の縦横比（幅 ÷ 高さ） */
    const val LANDSCAPE_ASPECT = 1.77820267686424474187f
    /** 縦画面の overlay の縦横比 */
    const val PORTRAIT_ASPECT = 0.56236559139784946237f

    /** 十字キーの受け持ちの範囲（中心と半分の大きさ） */
    val landscapeDpad = Item("dpad", "", 0.09462366f, 0.55640537f, 0.089583f, 0.159259f)
    val portraitDpad = Item("dpad", "", 0.21606119f, 0.63440860f, 0.159259f, 0.089583f)

    val landscape = listOf(
        Item("down", "dpad_down", 0.09462366f, 0.64340344f, 0.03440860f, 0.07552581f),
        Item("left", "dpad_left", 0.04569893f, 0.55640537f, 0.04247312f, 0.06118547f),
        Item("right", "dpad_right", 0.14354839f, 0.55640537f, 0.04247312f, 0.06118547f),
        Item("up", "dpad_up", 0.09462366f, 0.46940726f, 0.03440860f, 0.07552581f),
        Item("a", "button_a", 0.96236559f, 0.55640537f, 0.03440860f, 0.06118547f),
        Item("b", "button_b", 0.90537634f, 0.65774379f, 0.03440860f, 0.06118547f),
        Item("x", "button_x", 0.90537634f, 0.45506692f, 0.03440860f, 0.06118547f),
        Item("y", "button_y", 0.84838710f, 0.55640537f, 0.03440860f, 0.06118547f),
        Item("select", "button_select", 0.03333333f, 0.81835564f, 0.03010753f, 0.03824092f),
        Item("start", "button_start", 0.96666667f, 0.81835564f, 0.03010753f, 0.03824092f),
        Item("l", "button_l1", 0.03333333f, 0.28680688f, 0.03010753f, 0.04588910f),
        Item("l2", "button_l2", 0.03333333f, 0.16921606f, 0.03010753f, 0.04588910f),
        Item("l3", "button_l3", 0.03333333f, 0.05162524f, 0.03010753f, 0.04588910f),
        Item("r", "button_r1", 0.96666667f, 0.28680688f, 0.03010753f, 0.04588910f),
        Item("r2", "button_r2", 0.96666667f, 0.16921606f, 0.03010753f, 0.04588910f),
        Item("r3", "button_r3", 0.96666667f, 0.05162524f, 0.03010753f, 0.04588910f),
        Item("analog", "hotkey_analog", 0.02473118f, 0.95602294f, 0.02150538f, 0.03824092f),
        Item("fast", "hotkey_fast_forward", 0.1f, 0.95602294f, 0.02150538f, 0.03824092f),
        Item("hide", "hotkey_hide", 0.97526882f, 0.95602294f, 0.02150538f, 0.03824092f),
        Item("menu", "hotkey_menu", 0.9f, 0.956f, 0.0215f, 0.0382f),
        Item("menu2", "menu_hamburger", 0.1f, 0.044f, 0.0215f, 0.0382f),
    )

    val portrait = listOf(
        Item("down", "dpad_down", 0.21606119f, 0.68333333f, 0.06118547f, 0.04247312f),
        Item("left", "dpad_left", 0.12906310f, 0.63440860f, 0.07552581f, 0.03440860f),
        Item("right", "dpad_right", 0.30305927f, 0.63440860f, 0.07552581f, 0.03440860f),
        Item("up", "dpad_up", 0.21606119f, 0.58548387f, 0.06118547f, 0.04247312f),
        Item("a", "button_a", 0.88527725f, 0.63440860f, 0.06118547f, 0.03440860f),
        Item("b", "button_b", 0.78393881f, 0.69139785f, 0.06118547f, 0.03440860f),
        Item("x", "button_x", 0.78393881f, 0.57741935f, 0.06118547f, 0.03440860f),
        Item("y", "button_y", 0.68260038f, 0.63440860f, 0.06118547f, 0.03440860f),
        Item("select", "button_select", 0.40057361f, 0.78172043f, 0.05353728f, 0.02150538f),
        Item("start", "button_start", 0.59942639f, 0.78172043f, 0.05353728f, 0.02150538f),
        Item("l", "button_l1", 0.06883365f, 0.78602151f, 0.05353728f, 0.02580645f),
        Item("l2", "button_l2", 0.20650096f, 0.83763441f, 0.05353728f, 0.02580645f),
        Item("l3", "button_l3", 0.34416826f, 0.88924731f, 0.05353728f, 0.02580645f),
        Item("r", "button_r1", 0.93116635f, 0.78602151f, 0.05353728f, 0.02580645f),
        Item("r2", "button_r2", 0.79349904f, 0.83763441f, 0.05353728f, 0.02580645f),
        Item("r3", "button_r3", 0.65583174f, 0.88924731f, 0.05353728f, 0.02580645f),
        Item("analog", "hotkey_analog", 0.05353728f, 0.89354839f, 0.03824092f, 0.02150538f),
        Item("fast", "hotkey_fast_forward", 0.94646272f, 0.89354839f, 0.03824092f, 0.02150538f),
        Item("hide", "hotkey_hide", 0.94646272f, 0.96989247f, 0.03824092f, 0.02150538f),
        Item("menu", "hotkey_menu", 0.5f, 0.56452f, 0.03824092f, 0.02150538f),
        Item("menu2", "menu_hamburger", 0.0536f, 0.9698924f, 0.03824f, 0.021505f),
    )
}
