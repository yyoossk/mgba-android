package com.mgba.emulator

import androidx.core.content.FileProvider

/**
 * このアプリのファイルを、ほかのアプリ（カメラなど）に渡すための入り口（authority は「パッケージ名.files」）。
 * Godot（3D カートリッジメニュー）も自分の FileProvider を持っているので、ぶつからないように別の名前にしている。
 */
class AppFileProvider : FileProvider()
