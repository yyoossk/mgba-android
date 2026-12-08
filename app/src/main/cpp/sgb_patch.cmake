# mGBA 開発版の不具合の直しを安定版に移した写し（backport/。安定版のときだけ使う）
set(MGBA_BACKPORT_DIR "${CMAKE_CURRENT_LIST_DIR}/backport")

# スーパーゲームボーイの 2〜4 人用：mGBA の gb/io.c の一部を書き換えた写しを使う
# （元のファイルは変えない。2〜4 人目のボタンを mgbaAndroidSgbKeys から読む）
function(mgba_patch_sgb MGBA_SRC_DIR)
	set(GB_IO_SRC "${MGBA_SRC_DIR}/src/gb/io.c")
	file(READ "${GB_IO_SRC}" GB_IO_TEXT)
	string(REPLACE "	if (gb->sgbCurrentController != 0) {\n		keys = 0;\n	}"
		"	if (gb->sgbCurrentController != 0) {\n		extern uint8_t mgbaAndroidSgbKeys[4];\n		keys = mgbaAndroidSgbKeys[gb->sgbCurrentController & 3];\n	}"
		GB_IO_PATCHED "${GB_IO_TEXT}")
	if(GB_IO_PATCHED STREQUAL GB_IO_TEXT)
		message(WARNING "gb/io.c を書き換えられませんでした（SGB の 2〜4 人は使えません）")
		return()
	endif()
	# 第28弾：GBC の赤外線（RP レジスタ）を ir.c につなぐ
	string(REPLACE "			case GB_REG_SVBK:\n				GBMemorySwitchWramBank(&gb->memory, value);\n				value &= 7;\n				break;"
		"			case GB_REG_SVBK:\n				GBMemorySwitchWramBank(&gb->memory, value);\n				value &= 7;\n				break;\n			case GB_REG_RP: {\n				extern void mgbaAndroidIrWrite(struct GB*, uint8_t);\n				mgbaAndroidIrWrite(gb, value);\n				break;\n			}"
		GB_IO_PATCHED2 "${GB_IO_PATCHED}")
	string(REPLACE "	case GB_REG_KEY1:\n	case GB_REG_VBK:\n	case GB_REG_HDMA1:"
		"	case GB_REG_RP:\n		if (gb->model >= GB_MODEL_CGB) {\n			extern uint8_t mgbaAndroidIrRead(struct GB*);\n			return mgbaAndroidIrRead(gb);\n		}\n		break;\n	case GB_REG_KEY1:\n	case GB_REG_VBK:\n	case GB_REG_HDMA1:"
		GB_IO_PATCHED3 "${GB_IO_PATCHED2}")
	if(GB_IO_PATCHED3 STREQUAL GB_IO_PATCHED2 OR GB_IO_PATCHED2 STREQUAL GB_IO_PATCHED)
		message(WARNING "gb/io.c の赤外線を書き換えられませんでした")
	else()
		set(GB_IO_PATCHED "${GB_IO_PATCHED3}")
	endif()
	set(OUT "${CMAKE_CURRENT_BINARY_DIR}/gb_io_sgb.c")
	file(WRITE "${OUT}" "${GB_IO_PATCHED}")
	get_target_property(SRCS mgba SOURCES)
	set(NEW_SRCS "")
	set(FOUND OFF)
	foreach(S ${SRCS})
		if(S MATCHES "src/gb/io\\.c$")
			list(APPEND NEW_SRCS "${OUT}")
			set(FOUND ON)
		else()
			list(APPEND NEW_SRCS "${S}")
		endif()
	endforeach()
	if(FOUND)
		set_target_properties(mgba PROPERTIES SOURCES "${NEW_SRCS}")
		message(STATUS "SGB の 2〜4 人用に gb/io.c を差し替えました")
	else()
		message(WARNING "mgba の中に gb/io.c が見つかりませんでした")
	endif()
endfunction()

# カードeリーダーの画像読み取り：mGBA では FFmpeg があるときだけ使える部分を、
# 縮小処理をこのアプリのもの（features.c の FFmpegScale）に置き換えて使えるようにする
function(mgba_patch_ereader MGBA_SRC_DIR)
	set(SRC "${MGBA_SRC_DIR}/src/gba/cart/ereader.c")
	if(NOT EXISTS "${SRC}")
		return()
	endif()
	file(READ "${SRC}" TEXT)
	set(PATCHED "${TEXT}")
	string(REPLACE "#ifdef USE_FFMPEG" "#if 1 /* android: FFmpeg なしで使う */" PATCHED "${PATCHED}")
	string(REPLACE "#include \"feature/ffmpeg/ffmpeg-scale.h\"" "#include <mgba-util/vfs.h>\nvoid FFmpegScale(const void* input, int iwidth, int iheight, unsigned istride, void* output, int owidth, int oheight, unsigned ostride, enum mColorFormat format, int quality);" PATCHED "${PATCHED}")
	if(PATCHED STREQUAL TEXT)
		return()
	endif()
	set(OUT "${CMAKE_CURRENT_BINARY_DIR}/gba_ereader_scan.c")
	file(WRITE "${OUT}" "${PATCHED}")
	get_target_property(SRCS mgba SOURCES)
	set(NEW_SRCS "")
	foreach(S ${SRCS})
		if(S MATCHES "src/gba/cart/ereader\\.c$")
			list(APPEND NEW_SRCS "${OUT}")
		else()
			list(APPEND NEW_SRCS "${S}")
		endif()
	endforeach()
	set_target_properties(mgba PROPERTIES SOURCES "${NEW_SRCS}")
	message(STATUS "eリーダーの画像読み取りを有効にしました")
endfunction()

# ソースの一部を書き換えた写しを使う（元のファイルは変えない）。FROM と TO を組で並べる
function(mgba_replace_source MGBA_SRC_DIR REL OUTNAME)
	set(SRC "${MGBA_SRC_DIR}/${REL}")
	# 安定版で、開発版の直しを移した写しがあれば、そちらを書き換える
	if(NOT MGBA_SRC_DIR MATCHES "mgba-dev" AND EXISTS "${MGBA_BACKPORT_DIR}/${REL}")
		set(SRC "${MGBA_BACKPORT_DIR}/${REL}")
	endif()
	if(NOT EXISTS "${SRC}")
		return()
	endif()
	file(READ "${SRC}" TEXT)
	set(ORIG "${TEXT}")
	set(ARGS ${ARGN})
	list(LENGTH ARGS N)
	math(EXPR LAST "${N} - 1")
	foreach(I RANGE 0 ${LAST} 2)
		math(EXPR J "${I} + 1")
		list(GET ARGS ${I} FROM)
		list(GET ARGS ${J} TO)
		# CMake のリストは「;」で区切られるので、置き換えの文字列の中の「;」は @SC@ と書く
		string(REPLACE "@SC@" ";" FROM "${FROM}")
		string(REPLACE "@SC@" ";" TO "${TO}")
		string(REPLACE "${FROM}" "${TO}" TEXT "${TEXT}")
	endforeach()
	if(TEXT STREQUAL ORIG)
		message(WARNING "${REL} を書き換えられませんでした")
		return()
	endif()
	set(OUT "${CMAKE_CURRENT_BINARY_DIR}/${OUTNAME}")
	file(WRITE "${OUT}" "${TEXT}")
	get_target_property(SRCS mgba SOURCES)
	set(NEW_SRCS "")
	foreach(S ${SRCS})
		string(REGEX REPLACE "\\." "\\\\." RELRE "${REL}")
		if(S MATCHES "${RELRE}$")
			list(APPEND NEW_SRCS "${OUT}")
		else()
			list(APPEND NEW_SRCS "${S}")
		endif()
	endforeach()
	set_target_properties(mgba PROPERTIES SOURCES "${NEW_SRCS}")
	message(STATUS "${REL} を書き換えた写しを使います")
endfunction()

# GBA の Flash のメーカー（ID）を選べるように：mgbaAndroidFlashId が 0 でなければ、その ID を返す
function(mgba_patch_flash MGBA_SRC_DIR)
	# Flash のメーカーを選べるように・Flash や EEPROM の書き込みにかかる時間を本物どおりにできるように（第21弾）
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/savedata.c" "gba_savedata_flashid.c"
		"return FLASH_MFG_PANASONIC >> (address * 8)@SC@" "{ extern uint16_t mgbaAndroidFlashId@SC@ return (mgbaAndroidFlashId ? mgbaAndroidFlashId : FLASH_MFG_PANASONIC) >> (address * 8)@SC@ }"
		"return FLASH_MFG_SANYO >> (address * 8)@SC@" "{ extern uint16_t mgbaAndroidFlashId@SC@ return (mgbaAndroidFlashId ? mgbaAndroidFlashId : FLASH_MFG_SANYO) >> (address * 8)@SC@ }"
		"return FLASH_PANASONIC_MN63F805MNP >> (address * 8)@SC@" "{ extern uint16_t mgbaAndroidFlashId@SC@ return (mgbaAndroidFlashId ? mgbaAndroidFlashId : FLASH_PANASONIC_MN63F805MNP) >> (address * 8)@SC@ }"
		"return FLASH_SANYO_LE26FV10N1TS >> (address * 8)@SC@" "{ extern uint16_t mgbaAndroidFlashId@SC@ return (mgbaAndroidFlashId ? mgbaAndroidFlashId : FLASH_SANYO_LE26FV10N1TS) >> (address * 8)@SC@ }"
		"#define FLASH_ERASE_CYCLES 30000" "extern int mgbaAndroidFlashEraseCycles@SC@\n#define FLASH_ERASE_CYCLES mgbaAndroidFlashEraseCycles"
		"#define EEPROM_SETTLE_CYCLES 115000" "extern int mgbaAndroidEepromSettleCycles@SC@\n#define EEPROM_SETTLE_CYCLES mgbaAndroidEepromSettleCycles"
		"if (mTimingIsScheduled(savedata->timing, &savedata->dust) && (address >> 12) == savedata->settling) {" "\n#define MGBA_ANDROID_SAVE_TIMING (savedata->timing)\n	if (mTimingIsScheduled(savedata->timing, &savedata->dust) && ((address >> 12) == savedata->settling || savedata->settling == 0xFFFF)) {"
		"if (mTimingIsScheduled(&savedata->p->timing, &savedata->dust) && (address >> 12) == savedata->settling) {" "\n#define MGBA_ANDROID_SAVE_TIMING (&savedata->p->timing)\n	if (mTimingIsScheduled(&savedata->p->timing, &savedata->dust) && ((address >> 12) == savedata->settling || savedata->settling == 0xFFFF)) {"
		"mLOG(GBA_SAVE, DEBUG, \"Performing flash chip erase\")@SC@" "mLOG(GBA_SAVE, DEBUG, \"Performing flash chip erase\")@SC@ { extern int mgbaAndroidFlashChipCycles@SC@ if (mgbaAndroidFlashChipCycles > 0) { savedata->settling = 0xFFFF@SC@ mTimingDeschedule(MGBA_ANDROID_SAVE_TIMING, &savedata->dust)@SC@ mTimingSchedule(MGBA_ANDROID_SAVE_TIMING, &savedata->dust, mgbaAndroidFlashChipCycles)@SC@ } }")
endfunction()

# 安定版の GBA の UART：ふつうの通信の仕組みに流す（ドライバーがないと何もしない）
function(mgba_patch_uart MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/sio.c" "gba_sio_uart.c"
		"	case SIO_NORMAL_32:\n		return sio->drivers.normal@SC@" "	case SIO_NORMAL_32:\n	case SIO_UART:\n		return sio->drivers.normal@SC@"
		# 第28弾：汎用（GPIO）モードの RCNT を周辺機器（ソウルドールアダプタ・プラストオン・AGB-006）につなぐ
		"	sio->rcnt &= 0xF@SC@\n	sio->rcnt |= value & ~0xF@SC@" "	{ extern uint16_t mgbaAndroidRcntHook(struct GBASIO*, uint16_t, uint16_t)@SC@ sio->rcnt = mgbaAndroidRcntHook(sio, value, (uint16_t) ((sio->rcnt & 0xF) | (value & ~0xF)))@SC@ }")
endfunction()

# GB の MBC6（ネットでゲット）：フラッシュへの書き込み（第21弾）
function(mgba_patch_mbc6 MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gb/mbc.c" "gb_mbc_mbc6.c"
		"mLOG(GB_MBC, STUB, \"MBC6 unimplemented flash OE write: %04X:%02X\", address, value)@SC@" "{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }"
		"mLOG(GB_MBC, STUB, \"MBC6 unimplemented flash WE write: %04X:%02X\", address, value)@SC@" "{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }\n		break@SC@\n	case 0x10: case 0x11: case 0x12: case 0x13: case 0x14: case 0x15: case 0x16: case 0x17:\n	case 0x18: case 0x19: case 0x1A: case 0x1B: case 0x1C: case 0x1D: case 0x1E: case 0x1F:\n		{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }")
	mgba_replace_source(${MGBA_SRC_DIR} "src/gb/mbc/mbc.c" "gb_mbc_mbc_mbc6.c"
		"mLOG(GB_MBC, STUB, \"MBC6 unimplemented flash OE write: %04X:%02X\", address, value)@SC@" "{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }"
		"mLOG(GB_MBC, STUB, \"MBC6 unimplemented flash WE write: %04X:%02X\", address, value)@SC@" "{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }\n		break@SC@\n	case 0x10: case 0x11: case 0x12: case 0x13: case 0x14: case 0x15: case 0x16: case 0x17:\n	case 0x18: case 0x19: case 0x1A: case 0x1B: case 0x1C: case 0x1D: case 0x1E: case 0x1F:\n		{ extern void mgbaAndroidMbc6Write(struct GB*, uint16_t, uint8_t)@SC@ mgbaAndroidMbc6Write(gb, address, value)@SC@ }")
endfunction()

# オーバークロック（GBA・GB）：CPU が進めたサイクルを、ほかの部品（画面・音・タイマー）には少なく渡す。
#   mgbaAndroidClockPct が 100 より大きいとき、1 フレームのあいだに CPU がその割合だけ多く動く
#   割り切れない分は mgbaAndroidClockRest に持ち越す（ステートには残らないので、ロールバック通信では使わない）
function(mgba_patch_overclock MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/gba.c" "gba_gba_oc.c"
		"nextEvent = mTimingTick(&gba->timing, cycles < nextEvent ? nextEvent : cycles)@SC@"
		"{ extern int mgbaAndroidClockPct@SC@ extern int mgbaAndroidClockRest@SC@ int32_t t_ = cycles < nextEvent ? nextEvent : cycles@SC@ int pct_ = mgbaAndroidClockPct@SC@ if (pct_ > 100) { int64_t a_ = (int64_t) t_ * 100 + mgbaAndroidClockRest@SC@ t_ = (int32_t) (a_ / pct_)@SC@ mgbaAndroidClockRest = (int) (a_ - (int64_t) t_ * pct_)@SC@ } nextEvent = mTimingTick(&gba->timing, t_)@SC@ if (pct_ > 100 && nextEvent > 0) { int64_t c_ = ((int64_t) nextEvent * pct_ - mgbaAndroidClockRest + 99) / 100@SC@ if (c_ < 1) c_ = 1@SC@ nextEvent = c_ > 0x3FFFFFFF ? 0x3FFFFFFF : (int32_t) c_@SC@ } }")
	mgba_replace_source(${MGBA_SRC_DIR} "src/gb/gb.c" "gb_gb_oc.c"
		"nextEvent = cycles@SC@"
		"nextEvent = cycles@SC@ { extern int mgbaAndroidClockPct@SC@ extern int mgbaAndroidClockRest@SC@ if (mgbaAndroidClockPct > 100) { int64_t a_ = (int64_t) cycles * 100 + mgbaAndroidClockRest@SC@ nextEvent = (int32_t) (a_ / mgbaAndroidClockPct)@SC@ mgbaAndroidClockRest = (int) (a_ - (int64_t) nextEvent * mgbaAndroidClockPct)@SC@ } }"
		"// This loop cannot early exit until the SM83 run loop properly handles mid-M-cycle-exits\n			cpu->nextEvent = nextEvent@SC@"
		"{ extern int mgbaAndroidClockPct@SC@ extern int mgbaAndroidClockRest@SC@ if (mgbaAndroidClockPct > 100 && nextEvent > 0) { int64_t c_ = ((int64_t) nextEvent * mgbaAndroidClockPct - mgbaAndroidClockRest + 99) / 100@SC@ if (c_ < 1) c_ = 1@SC@ nextEvent = c_ > 0x3FFFFFFF ? 0x3FFFFFFF : (int32_t) c_@SC@ } }\n			cpu->nextEvent = nextEvent@SC@"
		"		cpu->executionState = SM83_CORE_HALT_BUG@SC@"
		"		{ extern int mgbaAndroidNoHaltBug@SC@ if (!mgbaAndroidNoHaltBug) cpu->executionState = SM83_CORE_HALT_BUG@SC@ }"
		"	return biosCrc@SC@"
		"	{ extern uint32_t mgbaAndroidBiosAlias(uint32_t)@SC@ return mgbaAndroidBiosAlias(biosCrc)@SC@ }")
	# GB：フレームの終わりを命令の区切りまで待つ処理は、CPU と画面の進み方の比がずれると待ち続けてしまうので、オーバークロック中は待たない
	mgba_replace_source(${MGBA_SRC_DIR} "src/gb/video.c" "gb_video_oc.c"
		"	if (video->p->cpu->executionState != SM83_CORE_FETCH) {\n		mTimingSchedule(timing, &video->frameEvent,"
		"	extern int mgbaAndroidClockPct@SC@\n	if (video->p->cpu->executionState != SM83_CORE_FETCH && mgbaAndroidClockPct <= 100) {\n		mTimingSchedule(timing, &video->frameEvent,")
endfunction()

# スプライトの 1 行あたりの数の上限をなくす（見た目だけ。ゲームの動きのタイミングは変えない）
#   GB：描く側（ソフトウェア描画）だけ 40 個まで並べる。GBA：1 行の OBJ の処理時間の上限をなくす
function(mgba_patch_sprites MGBA_SRC_DIR)
	set(HDR "${MGBA_SRC_DIR}/include/mgba/internal/gb/renderers/software.h")
	if(EXISTS "${HDR}")
		file(READ "${HDR}" H)
		string(REPLACE "struct GBVideoRendererSprite obj[GB_VIDEO_MAX_LINE_OBJ];" "struct GBVideoRendererSprite obj[GB_VIDEO_MAX_OBJ];" H2 "${H}")
		if(NOT H2 STREQUAL H)
			set(OVR "${CMAKE_CURRENT_BINARY_DIR}/override")
			file(WRITE "${OVR}/mgba/internal/gb/renderers/software.h" "${H2}")
			target_include_directories(mgba BEFORE PRIVATE "${OVR}")
			mgba_replace_source(${MGBA_SRC_DIR} "src/gb/renderers/software.c" "gb_renderers_software_spr.c"
				"for (i = 0@SC@ i < GB_VIDEO_MAX_OBJ && o < GB_VIDEO_MAX_LINE_OBJ@SC@ ++i) {"
				"extern int mgbaAndroidGbLineObj@SC@ int lineMax_ = mgbaAndroidGbLineObj > GB_VIDEO_MAX_LINE_OBJ ? GB_VIDEO_MAX_OBJ : GB_VIDEO_MAX_LINE_OBJ@SC@\n	for (i = 0@SC@ i < GB_VIDEO_MAX_OBJ && o < lineMax_@SC@ ++i) {"
				"if (o == 10) {" "if (o == lineMax_) {"
				"int16_t ids[GB_VIDEO_MAX_LINE_OBJ]@SC@" "int16_t ids[GB_VIDEO_MAX_OBJ]@SC@"
				"int16_t ids2[GB_VIDEO_MAX_LINE_OBJ]@SC@" "int16_t ids2[GB_VIDEO_MAX_OBJ]@SC@")
		endif()
	endif()
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/renderers/video-software.c" "gba_renderers_video_software_spr.c"
		"softwareRenderer->spriteCyclesRemaining = GBARegisterDISPCNTIsHblankIntervalFree(softwareRenderer->dispcnt) ? OBJ_HBLANK_FREE_LENGTH : OBJ_LENGTH@SC@"
		"{ extern int mgbaAndroidNoSpriteLimit@SC@ softwareRenderer->spriteCyclesRemaining = mgbaAndroidNoSpriteLimit ? 0x3FFFFFFF : GBARegisterDISPCNTIsHblankIntervalFree(softwareRenderer->dispcnt) ? OBJ_HBLANK_FREE_LENGTH : OBJ_LENGTH@SC@ }")
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/renderers/gl.c" "gba_renderers_gl_spr.c"
		"int spriteCyclesRemaining = GBARegisterDISPCNTIsHblankIntervalFree(glRenderer->dispcnt) ? OBJ_HBLANK_FREE_LENGTH : OBJ_LENGTH@SC@"
		"extern int mgbaAndroidNoSpriteLimit@SC@ int spriteCyclesRemaining = mgbaAndroidNoSpriteLimit ? 0x3FFFFFF : GBARegisterDISPCNTIsHblankIntervalFree(glRenderer->dispcnt) ? OBJ_HBLANK_FREE_LENGTH : OBJ_LENGTH@SC@")
endfunction()

# GBA の音を細かく作る（第24弾）
#   mgbaAndroidGbaHiRes：サウンドバイアスの細かさをいつも最高（262144Hz）にする（ゲームが選んだ周波数より細かく作る）
#   mgbaAndroidDsSmooth：8bit の音（ダイレクトサウンド）を、1 次のフィルターでなめらかにつなぐ（キンキンした感じを減らす）
function(mgba_patch_gba_audio MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/audio.c" "gba_audio_hq.c"
		"	audio->soundbias = value@SC@"
		"	{ extern int mgbaAndroidGbaHiRes@SC@ if (mgbaAndroidGbaHiRes) value = (uint16_t) ((value & ~0xC000) | 0xC000)@SC@ }\n	audio->soundbias = value@SC@"
		"		int psgShift = 4 - audio->volume@SC@"
		"		int psgShift = 4 - audio->volume@SC@\n		int dsA_ = audio->chA.samples[sample], dsB_ = audio->chB.samples[sample]@SC@\n		{ extern int mgbaAndroidDsSmooth@SC@ if (mgbaAndroidDsSmooth) { static int sA_, sB_@SC@ static const int k_[4] = { 200, 137, 81, 45 }@SC@ int kk_ = k_[GBARegisterSOUNDBIASGetResolution(audio->soundbias) & 3]@SC@ sA_ += (((dsA_ << 8) - sA_) * kk_) >> 8@SC@ sB_ += (((dsB_ << 8) - sB_) * kk_) >> 8@SC@ dsA_ = sA_ >> 8@SC@ dsB_ = sB_ >> 8@SC@ } }"
		"(audio->chA.samples[sample] << 2)" "(dsA_ << 2)"
		"(audio->chB.samples[sample] << 2)" "(dsB_ << 2)")
endfunction()

# 開発版の直しを移した写し（backport/）を安定版で使う。ほかの書き換えのあとに呼ぶ
#   ヘッダー（構造体が変わる）も差し替えるので、mGBA 本体と、mGBA の中身を使うターゲットの両方に呼ぶ
function(mgba_apply_backports MGBA_SRC_DIR)
	if(MGBA_SRC_DIR MATCHES "mgba-dev")
		return()
	endif()
	file(GLOB_RECURSE BP_SRCS RELATIVE "${MGBA_BACKPORT_DIR}" "${MGBA_BACKPORT_DIR}/src/*.c")
	get_target_property(SRCS mgba SOURCES)
	set(NEW_SRCS "")
	foreach(S ${SRCS})
		set(R "${S}")
		foreach(B ${BP_SRCS})
			string(REGEX REPLACE "\\." "\\\\." BRE "${B}")
			if(S MATCHES "${BRE}$")
				set(R "${MGBA_BACKPORT_DIR}/${B}")
			endif()
		endforeach()
		list(APPEND NEW_SRCS "${R}")
	endforeach()
	set_target_properties(mgba PROPERTIES SOURCES "${NEW_SRCS}")
	target_include_directories(mgba BEFORE PRIVATE "${MGBA_BACKPORT_DIR}/include")
	message(STATUS "開発版の不具合の直しを安定版に移した写しを使います（${MGBA_BACKPORT_DIR}）")
endfunction()

# v1.9.2：改造 ROM の互換性。mGBA はポケモンの改造 ROM（英語版の FireRed・Emerald・Ruby がもと）を見つけて
# Flash 128KB＋時計にするが、日本版など（Ruby・Sapphire・Emerald・FireRed・LeafGreen の全地域）がもとの改造 ROM は
# 見つけられず、セーブ・時計が合わないことがあった。ゲームコードで全地域を見て、元のままの ROM（アプリの索引で
# 中身が一致したもの）でなければ同じようにする
function(mgba_patch_pokehack MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/overrides.c" "gba_overrides_pokehack.c"
		"isPokemon = isPokemon || !strncmp(\"AXVE\", &((const char*) gba->memory.rom)[0xAC], 4)@SC@"
		"isPokemon = isPokemon || !strncmp(\"AXVE\", &((const char*) gba->memory.rom)[0xAC], 4)@SC@\n		{ extern int mgbaAndroidPokemonCode(const char*)@SC@ isPokemon = isPokemon || mgbaAndroidPokemonCode(&((const char*) gba->memory.rom)[0xAC])@SC@ }"
		"isKnownPokemon = gba->romCrc32 == pokemonTable[i]@SC@"
		"isKnownPokemon = gba->romCrc32 == pokemonTable[i]@SC@\n			}\n			{ extern int mgbaAndroidRomOfficial@SC@ if (mgbaAndroidRomOfficial) isKnownPokemon = true@SC@ }\n			if (0) {"
		# 改造 ROM には、元のソフト用の待機ループ（決まった番地）を使わない（番地がずれていると止まる・遅くなる）。
		# 待機ループは動かしながら見つける（detect）ので、軽さはほぼ変わらない
		"} else if (GBAOverrideFind(overrides, &override)) {\n			GBAOverrideApply(gba, &override)@SC@"
		"} else if (GBAOverrideFind(overrides, &override)) {\n			{ extern int mgbaAndroidRomOfficial@SC@ if (!mgbaAndroidRomOfficial) override.idleLoop = IDLE_LOOP_NONE@SC@ }\n			GBAOverrideApply(gba, &override)@SC@")
endfunction()
