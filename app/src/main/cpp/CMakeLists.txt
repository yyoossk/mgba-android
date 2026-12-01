cmake_minimum_required(VERSION 3.22.1)
project(mgbadroid C)

# mGBA 本体（git サブモジュール external/mgba、0.10.5）
set(MGBA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../external/mgba)
if(NOT EXISTS ${MGBA_DIR}/CMakeLists.txt)
	message(FATAL_ERROR "mGBA のソースがありません。git submodule update --init を実行してください")
endif()

# コアだけを静的ライブラリとして作る（Qt / SDL などのフロントエンドは作らない）
set(LIBMGBA_ONLY ON)
set(M_CORE_GBA ON)
set(M_CORE_GB ON)
# 最適化：リンク時最適化（LTO）と、使わない関数の削除
set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG -flto=thin -ffunction-sections -fdata-sections")
set(CMAKE_INTERPROCEDURAL_OPTIMIZATION OFF)

add_subdirectory(${MGBA_DIR} ${CMAKE_CURRENT_BINARY_DIR}/mgba EXCLUDE_FROM_ALL)

add_library(mgbadroid SHARED mgba_jni.c)
target_compile_definitions(mgbadroid PRIVATE M_CORE_GBA M_CORE_GB)
target_compile_options(mgbadroid PRIVATE -Wall)
target_link_options(mgbadroid PRIVATE -flto=thin -O3 -Wl,--gc-sections)
target_link_libraries(mgbadroid mgba android log aaudio m)
