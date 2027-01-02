# mGBA に足す機能（Lua スクリプト・GDB・モバイルアダプタ GB）
#   mGBA を「本体だけ」（LIBMGBA_ONLY）で作ると外部ライブラリを使う機能が全部切られるので、
#   Lua エンジンと GDB の部分はアプリ側で直接コンパイルする。
#
# このファイルのあるフォルダ（マクロの中では CMAKE_CURRENT_LIST_DIR が呼び出し側を指すため、include 時点で固定する）
set(_EXTRAS_DIR ${CMAKE_CURRENT_LIST_DIR})

# add_subdirectory(mGBA) の前に呼ぶ
macro(mgba_setup_extras LUA_SRC_DIR MOBILE_SRC_DIR WITH_DEBUGGER)
	# ---- Lua 5.4 ----
	file(GLOB _LUA_SOURCES ${LUA_SRC_DIR}/l*.c)
	list(FILTER _LUA_SOURCES EXCLUDE REGEX "/(lua|luac|ltests|onelua)\\.c$")
	add_library(mgba_lua STATIC ${_LUA_SOURCES})
	target_compile_definitions(mgba_lua PRIVATE LUA_USE_POSIX)
	target_include_directories(mgba_lua PUBLIC ${LUA_SRC_DIR})
	set_target_properties(mgba_lua PROPERTIES POSITION_INDEPENDENT_CODE ON)
	set(_EXTRAS_LUA_DIR ${LUA_SRC_DIR})

	# mGBA のスクリプト機能（本体側）とデバッガーの仕組みは有効にできる
	set(ENABLE_SCRIPTING ON)
	set(_EXTRAS_WITH_DEBUGGER ${WITH_DEBUGGER})
	if(${WITH_DEBUGGER})
		set(USE_DEBUGGERS ON)
	endif()

	# ---- libmobile（モバイルアダプタ GB） ----
	file(GLOB _MOBILE_SOURCES ${MOBILE_SRC_DIR}/*.c)
	# dns.c は、DNS 圧縮ポインタの循環で無限ループになる欠陥を直した写し
	# （libmobile_backport/dns.c）があればそちらを使う（元のファイルは変えない。
	# libmobile はサブモジュールで backport/ の仕組みの対象外のため、ここで差し替える）
	set(_MOBILE_DNS_BACKPORT ${_EXTRAS_DIR}/libmobile_backport/dns.c)
	if(EXISTS ${_MOBILE_DNS_BACKPORT})
		list(REMOVE_ITEM _MOBILE_SOURCES ${MOBILE_SRC_DIR}/dns.c)
		list(APPEND _MOBILE_SOURCES ${_MOBILE_DNS_BACKPORT})
		message(STATUS "libmobile の dns.c は直した写しを使います")
	endif()
	add_library(mgba_mobile STATIC ${_MOBILE_SOURCES})
	target_include_directories(mgba_mobile PUBLIC ${MOBILE_SRC_DIR})
	set_target_properties(mgba_mobile PROPERTIES POSITION_INDEPENDENT_CODE ON C_STANDARD 11)
endmacro()

# add_subdirectory(mGBA) のあと、アプリのライブラリ（TARGET）に足す
macro(mgba_add_extras TARGET MGBA_SRC_DIR)
	set(_EXTRA_SRC ${MGBA_SRC_DIR}/src/script/engines/lua.c)
	set_source_files_properties(${MGBA_SRC_DIR}/src/script/engines/lua.c PROPERTIES
		COMPILE_DEFINITIONS "USE_LUA;LUA_VERSION_ONLY=\"5.4\"")
	target_compile_definitions(${TARGET} PRIVATE APP_LUA)
	if(${_EXTRAS_WITH_DEBUGGER})
		# 安定版で、開発版の直しを移した写し（backport/）があればそちらを使う
		# （gdb-stub.c は mgba 本体のライブラリではなくここで直接コンパイルするので、
		# mgba_apply_backports の差し替えが届かない。mgba_replace_source と同じ条件で選ぶ）
		set(_GDB_STUB_SRC ${MGBA_SRC_DIR}/src/debugger/gdb-stub.c)
		if(NOT MGBA_SRC_DIR MATCHES "mgba-dev" AND EXISTS ${_EXTRAS_DIR}/backport/src/debugger/gdb-stub.c)
			set(_GDB_STUB_SRC ${_EXTRAS_DIR}/backport/src/debugger/gdb-stub.c)
			message(STATUS "gdb-stub.c は開発版の直しを移した写しを使います")
		endif()
		list(APPEND _EXTRA_SRC ${_GDB_STUB_SRC})
		target_compile_definitions(${TARGET} PRIVATE APP_GDB_STUB)
	endif()
	target_sources(${TARGET} PRIVATE ${_EXTRA_SRC})
	target_include_directories(${TARGET} PRIVATE ${_EXTRAS_LUA_DIR} ${MGBA_SRC_DIR}/src)
	target_link_libraries(${TARGET} mgba_lua mgba_mobile)
endmacro()

# RetroAchievements（rcheevos）。ROM の MD5 はアプリ側で計算するので、rhash は md5 だけ使う
macro(mgba_add_cheevos TARGET RCHEEVOS_DIR)
	if(EXISTS ${RCHEEVOS_DIR}/include/rc_client.h)
		file(GLOB _RC_SOURCES ${RCHEEVOS_DIR}/src/rcheevos/*.c ${RCHEEVOS_DIR}/src/rapi/*.c)
		list(APPEND _RC_SOURCES ${RCHEEVOS_DIR}/src/rc_client.c ${RCHEEVOS_DIR}/src/rc_compat.c
			${RCHEEVOS_DIR}/src/rc_util.c ${RCHEEVOS_DIR}/src/rc_version.c ${RCHEEVOS_DIR}/src/rhash/md5.c)
		add_library(mgba_rcheevos STATIC ${_RC_SOURCES})
		target_include_directories(mgba_rcheevos PUBLIC ${RCHEEVOS_DIR}/include ${RCHEEVOS_DIR}/src/rhash)
		set_target_properties(mgba_rcheevos PROPERTIES POSITION_INDEPENDENT_CODE ON C_STANDARD 99)
		target_compile_definitions(${TARGET} PRIVATE APP_CHEEVOS)
		target_link_libraries(${TARGET} mgba_rcheevos)
		message(STATUS "RetroAchievements（rcheevos）を使います")
	endif()
endmacro()
