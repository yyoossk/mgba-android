cmake_minimum_required(VERSION 3.22.1)
project(mgbadroid C)

# mGBA 本体（git サブモジュール）
#   安定版 : external/mgba（0.10.5）
#   開発版 : external/mgba-dev（master）… -DMGBA_DEV=ON のとき
option(MGBA_DEV "mGBA の開発版を使う" OFF)
if(MGBA_DEV)
	set(MGBA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../external/mgba-dev)
else()
	set(MGBA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../external/mgba)
endif()
if(NOT EXISTS ${MGBA_DIR}/CMakeLists.txt)
	message(FATAL_ERROR "mGBA のソースがありません。git submodule update --init を実行してください")
endif()

# コアだけを静的ライブラリとして作る（Qt / SDL などのフロントエンドは作らない）
set(LIBMGBA_ONLY ON)
set(M_CORE_GBA ON)
set(M_CORE_GB ON)
set(USE_LZMA ON) # 7z の ROM を読めるようにする（mGBA 同梱の LZMA SDK を使う）
# 最適化：リンク時最適化（LTO）と、使わない関数の削除
set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG -flto=thin -ffunction-sections -fdata-sections")
set(CMAKE_INTERPROCEDURAL_OPTIMIZATION OFF)

# GBA を GPU で描く（mGBA の GL レンダラー。OpenGL ES 3）
set(BUILD_GLES3 ON)

include(CheckCCompilerFlag)
# 新しい ARM の端末向けに命令の並べ方を合わせる（古い端末でも動く。命令の種類は変えない）
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
	check_c_compiler_flag("-mtune=cortex-a76" HAS_MTUNE)
	if(HAS_MTUNE)
		set(CMAKE_C_FLAGS_RELEASE "${CMAKE_C_FLAGS_RELEASE} -mtune=cortex-a76")
	endif()
endif()

# PGO：実際に動かしたときの記録（pgo/mgba.profdata）を使って最適化する。
#   記録は tools/make_pgo.sh で作る（安定版の mGBA 用）。読めないコンパイラーでは使わない
set(PGO_PROFILE ${CMAKE_CURRENT_SOURCE_DIR}/pgo/mgba.profdata)
if(EXISTS ${PGO_PROFILE} AND NOT MGBA_DEV AND CMAKE_BUILD_TYPE STREQUAL "Release")
	set(CMAKE_REQUIRED_FLAGS "-fprofile-instr-use=${PGO_PROFILE}")
	check_c_compiler_flag("-fprofile-instr-use=${PGO_PROFILE}" HAS_PGO)
	unset(CMAKE_REQUIRED_FLAGS)
	if(HAS_PGO)
		set(CMAKE_C_FLAGS_RELEASE "${CMAKE_C_FLAGS_RELEASE} -fprofile-instr-use=${PGO_PROFILE} -Wno-profile-instr-unprofiled -Wno-profile-instr-out-of-date -Wno-backend-plugin")
		message(STATUS "PGO を使います: ${PGO_PROFILE}")
	endif()
endif()

# Lua スクリプト・GDB（安定版のみ）・モバイルアダプタ GB
set(EXTERNAL_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../external)
include(${CMAKE_CURRENT_SOURCE_DIR}/extras.cmake)
if(MGBA_DEV)
	mgba_setup_extras(${EXTERNAL_DIR}/lua ${EXTERNAL_DIR}/libmobile OFF)
else()
	mgba_setup_extras(${EXTERNAL_DIR}/lua ${EXTERNAL_DIR}/libmobile ON)
endif()

add_subdirectory(${MGBA_DIR} ${CMAKE_CURRENT_BINARY_DIR}/mgba EXCLUDE_FROM_ALL)

include(${CMAKE_CURRENT_SOURCE_DIR}/sgb_patch.cmake)
mgba_patch_sgb(${MGBA_DIR})
mgba_patch_ereader(${MGBA_DIR})
mgba_patch_flash(${MGBA_DIR})
mgba_patch_mbc6(${MGBA_DIR})
mgba_patch_overclock(${MGBA_DIR})
mgba_patch_sprites(${MGBA_DIR})
mgba_patch_gba_audio(${MGBA_DIR})
mgba_patch_pokehack(${MGBA_DIR})
mgba_patch_sensors(${MGBA_DIR}) # モーションセンサー：コア側の消費を参照実装のモデルへ（GBARecomp / GBE+）
if(NOT MGBA_DEV)
	mgba_patch_uart(${MGBA_DIR})
	mgba_patch_celioclock(${MGBA_DIR}) # 安定版だけ：celio 方式の CPU オーバークロック（Thumb 側の 1 行。ほかは backport 側）
endif()
if(MGBA_DEV)
	mgba_patch_rombank(${MGBA_DIR}) # 開発版：64MiB / 128MiB の ROM と Flash のセーブ拡張・追加 RAM（安定版は backport 側）
endif()
mgba_apply_backports(${MGBA_DIR}) # 安定版：開発版の不具合の直しを移す（最後に）

add_library(mgbadroid SHARED mgba_jni.c)
if(NOT MGBA_DEV)
	target_include_directories(mgbadroid BEFORE PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/backport/include) # mGBA 本体と同じ構造体を見る
endif()
# mGBA 本体と同じ定義でコンパイルする（構造体の中身が定義によって変わるため、違うと壊れる）
get_target_property(MGBA_DEFS mgba COMPILE_DEFINITIONS)
get_directory_property(MGBA_DIR_DEFS DIRECTORY ${MGBA_DIR} COMPILE_DEFINITIONS)
list(APPEND MGBA_DEFS ${MGBA_DIR_DEFS})
target_compile_definitions(mgbadroid PRIVATE ${MGBA_DEFS})
if(MGBA_DEV)
	target_include_directories(mgbadroid BEFORE PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/override-rombank) # 開発版：rombank のヘッダー写し（GBAMemory 等の並びを本体と揃える）
	target_compile_definitions(mgbadroid PRIVATE MGBA_DEV)
	# 開発版のコアは libmgbadroid_dev.so という名前にする（安定版のアプリにも入れて、ゲームごとに選べるようにする）
	set_target_properties(mgbadroid PROPERTIES OUTPUT_NAME mgbadroid_dev)
	# 安定版のアプリに入れるための写し（app/build/devcore/<ABI>/）
	set(DEVCORE_OUT ${CMAKE_CURRENT_SOURCE_DIR}/../../../build/devcore/${CMAKE_ANDROID_ARCH_ABI})
	add_custom_command(TARGET mgbadroid POST_BUILD
		COMMAND ${CMAKE_COMMAND} -E make_directory ${DEVCORE_OUT}
		COMMAND ${CMAKE_COMMAND} -E copy $<TARGET_FILE:mgbadroid> ${DEVCORE_OUT}/libmgbadroid_dev.so)
endif()
message(STATUS "mGBA の定義: ${MGBA_DEFS}")
target_compile_options(mgbadroid PRIVATE -Wall)
target_link_options(mgbadroid PRIVATE -flto=thin -O3 -Wl,--gc-sections)
target_link_libraries(mgbadroid mgba android log aaudio OpenSLES EGL GLESv3 m z nativewindow vulkan) # z：ロールバック通信の CRC、nativewindow：AHardwareBuffer、OpenSLES：音の出力（RetroArch と同じ OpenSL ES）
target_compile_definitions(mgbadroid PRIVATE USE_VULKAN) # Vulkan で画面に出す（使えない端末では OpenGL）
mgba_add_extras(mgbadroid ${MGBA_DIR})
mgba_add_cheevos(mgbadroid ${EXTERNAL_DIR}/rcheevos)

# Android Frame Pacing（Swappy）。見つかったときだけ使う
find_package(games-frame-pacing CONFIG)
if(games-frame-pacing_FOUND)
	target_compile_definitions(mgbadroid PRIVATE USE_SWAPPY)
	target_link_libraries(mgbadroid games-frame-pacing::swappy_static)
	# Swappy は C++ で書かれているので、C++ の標準ライブラリ（共有）と一緒につなぐ
	enable_language(CXX)
	set_target_properties(mgbadroid PROPERTIES LINKER_LANGUAGE CXX)
	message(STATUS "Swappy を使います")
endif()
