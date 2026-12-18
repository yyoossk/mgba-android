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

# celio 方式の CPU オーバークロック（命令にかかるサイクルを 1/N に数える）を安定版だけに使う。
#   ARM 側の命令定義マクロと arm.h・gba.h・gba.c・core.c・arm.c は backport/ の写し側で入れてある。
#   ここでは写しのない Thumb 側（src/arm/isa-thumb.c）の命令定義マクロ 1 か所だけを書き換える
#   （cpu->cycles += currentCycles; はこのファイルに 1 か所だけ）。
#   効かせるかどうかは GBASetOverclock（backport の gba.c）が「32MiB を超える ROM のときだけ」に
#   絞っており、通常の ROM では overclockShift が 0 のままでマクロ自体が何もしない
function(mgba_patch_celioclock MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/arm/isa-thumb.c" "arm_isa_thumb_celioclock.c"
		"cpu->cycles += currentCycles@SC@"
		"ARM_OVERCLOCK_CYCLES(cpu, currentCycles)@SC@ \\
		cpu->cycles += currentCycles@SC@")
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
		"} else if (GBAOverrideFind(overrides, &override)) {\n			{ extern int mgbaAndroidRomOfficial@SC@ if (!mgbaAndroidRomOfficial) override.idleLoop = 0xFFFFFFFF@SC@ }\n			GBAOverrideApply(gba, &override)@SC@")
endfunction()

# モーションセンサー：コア側の消費を、実績のある参照実装のモデルに置き換える
# （作業指示: ~/workspace/.mgba-sensor-exactport/workorder.md）
#   ワリオ（GBA ジャイロ）= GBARecomp の GbaGyro（src/gba/gba_gyro.cpp）。
#     状態は mGBA の gyroSample（= shift_）と gyroEdge（= clock_high_）をそのまま使うので、
#     セーブステートの並びは変わらない。値の元（sample offset）は mgba_jni.c の
#     mgbaAndroidGyroOffset() が持ち、capture の瞬間に最新値を読む
#   GBA 傾き = GBE+ の値モデル（src/gba/gamepad.cpp）。前端がモデルで作った
#     sensor_x / sensor_y を mgbaAndroidGbaTiltSensorX/Y() 経由で読む
#   カービィ（GB MBC7）はパッチしない: 消費はコア素の mbc.c がハードウェア
#     モデルそのもの（中心 0x81D0、ラッチ必須）で、GBE+ のモデル（中心 2047）は
#     一次資料で誤りとされた系譜のため使わない（第2回調査報告書。作業指示の D10）
function(mgba_patch_sensors MGBA_SRC_DIR)
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/cart/gpio.c" "gba_cart_gpio_sensors.c"
		"void _gyroReadPins(struct GBACartridgeHardware* hw) {\n\tstruct mRotationSource* gyro = hw->p->rotationSource@SC@\n\tif (!gyro || !gyro->readGyroZ) {\n\t\treturn@SC@\n\t}\n\n\t// Write bit on falling edge\n\tbool doOutput = hw->gyroEdge && !(hw->pinState & 2)@SC@\n\tif (hw->pinState & 1) {\n\t\tif (gyro->sample) {\n\t\t\tgyro->sample(gyro)@SC@\n\t\t}\n\t\tint32_t sample = gyro->readGyroZ(gyro)@SC@\n\n\t\t// Normalize to ~12 bits, focused on 0x700\n\t\thw->gyroSample = (sample >> 21) + 0x700@SC@ // Crop off an extra bit so that we can't go negative\n\t\tdoOutput = true@SC@\n\t}\n\n\tif (doOutput) {\n\t\tunsigned bit = hw->gyroSample >> 15@SC@\n\t\thw->gyroSample <<= 1@SC@\n\t\t_outputPins(hw, bit << 2)@SC@\n\t}\n\n\thw->gyroEdge = !!(hw->pinState & 2)@SC@\n}"
		"void _gyroReadPins(struct GBACartridgeHardware* hw) {\n\t/* GBARecomp の GbaGyro::gpio_write（src/gba/gba_gyro.cpp）の移植。\n\t   状態の対応: shift_ = hw->gyroSample、clock_high_ = hw->gyroEdge。\n\t   output_level_ / output_valid_ は、ビットが出る瞬間に _outputPins で届ける形に置く\n\t   （mGBA のバスは出す瞬間に届ける方式。GBARecomp は保持して読み出し時に駆動する）。\n\t   ランブル（ピン3）は GBARecomp では rumble_on_ だが、mGBA では別の _rumbleReadPins が\n\t   同じピン書き込みから同じ意味で処理するため、ここには置かない。\n\t   中心だけは GBARecomp の 0x700 ではなく GBATEK 実測の 0x6C0（VBA-Next / VBA-GX も一致。\n\t   第2回調査報告書。作業指示の D9）: ゲームは電源投入時とマイクロゲーム間に自動で\n\t   較正するため、静止値は一貫して 0x6C0 に保つ */\n\tuint8_t pins = hw->pinState & 0x0F@SC@\n\n\t/* The serial converter presents the next bit on a falling clock edge. */\n\tbool output = hw->gyroEdge && !(pins & 0x02)@SC@\n\tif (pins & 0x01) {\n\t\t/* capture_sample(): shift_ = 中心 + sample_offset_。\n\t\t   sample_offset_ はホストが最後に set_sample_offset した値。ここでは前端が原子変数に\n\t\t   置いた最新の offset を capture の瞬間に読む（GBARecomp が使用時点で\n\t\t   SDL_SensorUpdate + GetData するのと同じ意味） */\n\t\textern int32_t mgbaAndroidGyroOffset(void)@SC@\n\t\tint offset = mgbaAndroidGyroOffset()@SC@\n\t\t/* set_sample_offset（gba_gyro.cpp）のクランプは [-中心, 0xFFF-中心] の形。\n\t\t   中心が 0x6C0 のため [-0x6C0, +0x93F] になる */\n\t\tif (offset < -0x6C0) {\n\t\t\toffset = -0x6C0@SC@\n\t\t}\n\t\tif (offset > 0x93F) {\n\t\t\toffset = 0x93F@SC@\n\t\t}\n\t\thw->gyroSample = (uint16_t) (0x6C0 + offset)@SC@\n\t\toutput = true@SC@\n\t}\n\n\tif (output) {\n\t\tunsigned bit = (hw->gyroSample >> 15) != 0@SC@\n\t\thw->gyroSample <<= 1@SC@\n\t\t_outputPins(hw, bit << 2)@SC@\n\t}\n\n\thw->gyroEdge = !!(pins & 0x02)@SC@\n}"
		"\t\t\tstruct mRotationSource* rotationSource = hw->p->rotationSource@SC@\n\t\t\tif (!rotationSource || !rotationSource->readTiltX || !rotationSource->readTiltY) {\n\t\t\t\treturn@SC@\n\t\t\t}\n\t\t\tif (rotationSource->sample) {\n\t\t\t\trotationSource->sample(rotationSource)@SC@\n\t\t\t}\n\t\t\tint32_t x = rotationSource->readTiltX(rotationSource)@SC@\n\t\t\tint32_t y = rotationSource->readTiltY(rotationSource)@SC@\n\t\t\t// Normalize to ~12 bits, focused on 0x3A0\n\t\t\thw->tiltX = 0x3A0 - (x >> 22)@SC@\n\t\t\thw->tiltY = 0x3A0 - (y >> 22)@SC@"
		"\t\t\t/* GBE+ の傾きモデル（src/gba/gamepad.cpp の process_gyroscope の傾き側）が\n\t\t\t   前端で作った sensor_x / sensor_y を、そのままラッチする。\n\t\t\t   読み出し（GBAHardwareTiltRead）の形は GBE+ のレジスタ像\n\t\t\t   （src/gba/mmu.cpp の process_motion: X 上位に 0x80 を立てる）と一致する */\n\t\t\textern int32_t mgbaAndroidGbaTiltSensorX(void)@SC@\n\t\t\textern int32_t mgbaAndroidGbaTiltSensorY(void)@SC@\n\t\t\thw->tiltX = (uint16_t) mgbaAndroidGbaTiltSensorX()@SC@\n\t\t\thw->tiltY = (uint16_t) mgbaAndroidGbaTiltSensorY()@SC@")
endfunction()

# すでに別の書き換えが入った写し（ビルドフォルダ側）を土台にして、さらに書き換える。
# 土台の写しがなければ元のソースを使う。差し替え先は、元の並びでも写しの名前でも置き換える
function(mgba_replace_source_chained MGBA_SRC_DIR REL PREV_OUT OUTNAME)
	set(SRC "${MGBA_SRC_DIR}/${REL}")
	if(EXISTS "${CMAKE_CURRENT_BINARY_DIR}/${PREV_OUT}")
		set(SRC "${CMAKE_CURRENT_BINARY_DIR}/${PREV_OUT}")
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
	string(REGEX REPLACE "\\." "\\\\." RELRE "${REL}")
	string(REGEX REPLACE "\\." "\\\\." PREVRE "${PREV_OUT}")
	foreach(S ${SRCS})
		if(S MATCHES "${RELRE}$" OR S MATCHES "${PREVRE}$")
			list(APPEND NEW_SRCS "${OUT}")
		else()
			list(APPEND NEW_SRCS "${S}")
		endif()
	endforeach()
	set_target_properties(mgba PROPERTIES SOURCES "${NEW_SRCS}")
	message(STATUS "${REL} を書き換えた写しを使います")
endfunction()

# 64MiB / 128MiB の ROM と、Flash のセーブ拡張（mGBA celio edition の rom128 の仕組みを開発版へ）
#   ROM は大きさちょうどのときだけ：64MiB は後ろ半分が 0x0A000000 の窓に、128MiB は
#   0x0B7FFF00 への決まった書き込みでバンク 1〜3 を窓に切り替える。32MiB 以下は今までどおり。
#   セーブは、ゲームが Flash のバンク 2 以上に書き込んだときだけ 6MiB / 16MiB に広がる。
#   開発版だけに使う（安定版は backport/ の写し側で同じことをしている）。
#   gba.c と savedata.c は、オーバークロック・Flash ID の書き換えが入った写しを土台にする
function(mgba_patch_rombank MGBA_SRC_DIR)
	# ヘッダー：構造体の末尾に項目を足した写しを使う（今ある項目の並びは変えない）
	# 置き場所は sprites の override と分ける：JNI 側（mgbadroid）にも同じ並びを見せる必要があるため、
	# CMakeLists.txt の開発版の所でこのフォルダだけを JNI 側にも先頭に入れる
	set(OVR "${CMAKE_CURRENT_BINARY_DIR}/override-rombank")
	set(MEMHDR "${MGBA_SRC_DIR}/include/mgba/internal/gba/memory.h")
	if(EXISTS "${MEMHDR}")
		file(READ "${MEMHDR}" H)
		string(REPLACE "enum {\n\tAGB_PRINT_BASE = 0x00FD0000," "enum {\n\tGBA_ROM_BANK_REG = 0x0B7FFF00,\n\tGBA_ROM_BANK_KEY1 = 0xB128,\n\tGBA_ROM_BANK_KEY2 = 0x5A0E,\n\tAGB_PRINT_BASE = 0x00FD0000," H2 "${H}")
		string(REPLACE "\tGBA_REGION_BIOS = 0x0,\n" "\tGBA_REGION_BIOS = 0x0,\n\tGBA_REGION_XRAM = 0x1, // extra RAM: 0x01000000-0x01FFFFFF, no wait states\n" H2 "${H2}")
		string(REPLACE "\tGBA_BASE_BIOS = 0x00000000,\n" "\tGBA_BASE_BIOS = 0x00000000,\n\tGBA_BASE_XRAM = 0x01000000,\n" H2 "${H2}")
		string(REPLACE "\tGBA_SIZE_FLASH1M = 0x00020000,\n" "\tGBA_SIZE_FLASH1M = 0x00020000,\n\tGBA_SIZE_XRAM = 0x01000000,\n" H2 "${H2}")
		string(REPLACE "\tuint16_t* agbPrintBufferBackup;\n};" "\tuint16_t* agbPrintBufferBackup;\n\n\tuint32_t romBankAdd;\n\tuint16_t romKeyVal;\n\tuint8_t romKeySeq;\n\n\t// Extra RAM (XRAM): allocated only while a 64MiB/128MiB ROM is loaded; NULL otherwise\n\tuint32_t* xram;\n\tbool xramEnabled;\n};" H3 "${H2}")
		if(NOT H3 STREQUAL H)
			file(WRITE "${OVR}/mgba/internal/gba/memory.h" "${H3}")
			target_include_directories(mgba BEFORE PRIVATE "${OVR}")
			message(STATUS "gba/memory.h を書き換えた写しを使います")
		else()
			message(WARNING "gba/memory.h を書き換えられませんでした")
		endif()
	endif()
	set(SAVEHDR "${MGBA_SRC_DIR}/include/mgba/internal/gba/savedata.h")
	if(EXISTS "${SAVEHDR}")
		file(READ "${SAVEHDR}" H)
		string(REPLACE "\tenum FlashStateMachine flashState;\n};" "\tenum FlashStateMachine flashState;\n\n\t// Flash extension: banks 2 and up exist only after the game writes to them.\n\t// flashExtSize is the size held now: 6MB (banks 0-95) or 16MB (banks 0-255); it grows only when needed.\n\tbool flashExt;\n\tsize_t flashExtSize;\n\t// Bank the game switched to that is beyond the data held (reads see erased flash; -1 if none)\n\tint pendingBank;\n};\n\n// Largest flash extension: 16MB, 256 banks of 64KB (the bank number is one byte)\n#define GBA_SIZE_FLASH_EXT 0x01000000\n#define GBA_FLASH_EXT_BANKS (GBA_SIZE_FLASH_EXT >> 16)\n// The earlier 6MB extension (96 banks)\n#define GBA_SIZE_FLASH_EXT_6M 0x00600000\n#define GBA_FLASH_EXT_6M_BANKS (GBA_SIZE_FLASH_EXT_6M >> 16)\n// Size of saves written by the earlier 1MiB extension (16 banks)\n#define GBA_SIZE_FLASH_EXT_1M 0x00100000" H2 "${H}")
		if(NOT H2 STREQUAL H)
			file(WRITE "${OVR}/mgba/internal/gba/savedata.h" "${H2}")
			target_include_directories(mgba BEFORE PRIVATE "${OVR}")
			message(STATUS "gba/savedata.h を書き換えた写しを使います")
		else()
			message(WARNING "gba/savedata.h を書き換えられませんでした")
		endif()
	endif()
	set(SERHDR "${MGBA_SRC_DIR}/include/mgba/internal/gba/serialize.h")
	if(EXISTS "${SERHDR}")
		file(READ "${SERHDR}" H)
		string(REPLACE "\tGBA_SUBSYSTEM_SIO_DRIVER = 1,\n\tGBA_SUBSYSTEM_MAX," "\tGBA_SUBSYSTEM_SIO_DRIVER = 1,\n\tGBA_SUBSYSTEM_XRAM = 2, // extra RAM\n\tGBA_SUBSYSTEM_MAX," H2 "${H}")
		if(NOT H2 STREQUAL H)
			file(WRITE "${OVR}/mgba/internal/gba/serialize.h" "${H2}")
			target_include_directories(mgba BEFORE PRIVATE "${OVR}")
			message(STATUS "gba/serialize.h を書き換えた写しを使います")
		else()
			message(WARNING "gba/serialize.h を書き換えられませんでした")
		endif()
	endif()
	# gba.c：ROM の読み込み（大きさで分ける）・リセット時のマスク・ROM の解放
	mgba_replace_source_chained(${MGBA_SRC_DIR} "src/gba/gba.c" "gba_gba_oc.c" "gba_gba_rombank.c"
		"\t\t} else {\n\t\t\tgba->memory.rom = vf->map(vf, GBA_SIZE_ROM0, MAP_READ)@SC@\n\t\t\tgba->memory.romSize = GBA_SIZE_ROM0@SC@\n\t\t}\n\t\tgba->pristineRomSize = GBA_SIZE_ROM0@SC@"
		"\t\t} else if (gba->pristineRomSize == GBA_SIZE_ROM0 * 4) {\n\t\t\t// 128MiB ROM: banks 1..3 are switched into 0x0A000000-0x0BFFFFFF by writing to GBA_ROM_BANK_REG (only the first 64MiB reach the instruction fetch mask)\n\t\t\tgba->memory.rom = vf->map(vf, gba->pristineRomSize, MAP_READ)@SC@\n\t\t\tgba->memory.romSize = gba->pristineRomSize@SC@\n\t\t} else if (gba->pristineRomSize == GBA_SIZE_ROM0 * 2) {\n\t\t\t// 64MiB ROM: second half is mapped at 0x0A000000-0x0BFFFFFF\n\t\t\tgba->memory.rom = vf->map(vf, gba->pristineRomSize, MAP_READ)@SC@\n\t\t\tgba->memory.romSize = gba->pristineRomSize@SC@\n\t\t} else {\n\t\t\tgba->memory.rom = vf->map(vf, GBA_SIZE_ROM0, MAP_READ)@SC@\n\t\t\tgba->memory.romSize = GBA_SIZE_ROM0@SC@\n\t\t}\n\t\tif (gba->memory.romSize <= GBA_SIZE_ROM0) {\n\t\t\tgba->pristineRomSize = GBA_SIZE_ROM0@SC@\n\t\t}"
		"\tgba->yankedRomSize = 0@SC@\n\tgba->memory.romMask = toPow2(gba->memory.romSize) - 1@SC@\n\tgba->romCrc32 = doCrc32(gba->memory.rom, gba->pristineRomSize)@SC@"
		"\tgba->yankedRomSize = 0@SC@\n\tgba->memory.romMask = toPow2(gba->memory.romSize) - 1@SC@\n\tif (gba->memory.romSize > GBA_SIZE_ROM0 * 2) {\n\t\tgba->memory.romMask = GBA_SIZE_ROM0 * 2 - 1@SC@\n\t}\n\tgba->memory.romBankAdd = 0@SC@\n\tgba->memory.romKeySeq = 0@SC@\n\tgba->romCrc32 = doCrc32(gba->memory.rom, gba->pristineRomSize)@SC@"
		"\tif (gba->yankedRomSize) {\n\t\tgba->memory.romSize = gba->yankedRomSize@SC@\n\t\tgba->memory.romMask = toPow2(gba->memory.romSize) - 1@SC@\n\t\tgba->yankedRomSize = 0@SC@\n\t}"
		"\tif (gba->yankedRomSize) {\n\t\tgba->memory.romSize = gba->yankedRomSize@SC@\n\t\tgba->memory.romMask = toPow2(gba->memory.romSize) - 1@SC@\n\t\tif (gba->memory.romSize > GBA_SIZE_ROM0 * 2) {\n\t\t\tgba->memory.romMask = GBA_SIZE_ROM0 * 2 - 1@SC@\n\t\t}\n\t\tgba->yankedRomSize = 0@SC@\n\t}"
		"\t\tmappedMemoryFree(gba->memory.rom, GBA_SIZE_ROM0)@SC@"
		"\t\tmappedMemoryFree(gba->memory.rom, gba->memory.romSize > GBA_SIZE_ROM0 * 2 ? GBA_SIZE_ROM0 * 4 : (gba->memory.romSize > GBA_SIZE_ROM0 ? GBA_SIZE_ROM0 * 2 : GBA_SIZE_ROM0))@SC@"
		"\tgba->memory.romBankAdd = 0@SC@\n\tgba->memory.romKeySeq = 0@SC@\n\tgba->romCrc32 = doCrc32(gba->memory.rom, gba->pristineRomSize)@SC@"
		"\tgba->memory.romBankAdd = 0@SC@\n\tgba->memory.romKeySeq = 0@SC@\n\tif (!gba->memory.xram && gba->memory.romSize > GBA_SIZE_ROM0) {\n\t\t// Extra RAM is only for the 64MiB/128MiB ROMs above@SC@ normal ROMs never allocate it\n\t\tgba->memory.xram = anonymousMemoryMap(GBA_SIZE_XRAM)@SC@\n\t\tgba->memory.xramEnabled = gba->memory.xram != NULL@SC@\n\t}\n\tgba->romCrc32 = doCrc32(gba->memory.rom, gba->pristineRomSize)@SC@"
		"\tgba->memory.rom = NULL@SC@\n\tgba->memory.romSize = 0@SC@\n\tgba->memory.romMask = 0@SC@"
		"\tgba->memory.rom = NULL@SC@\n\tgba->memory.romSize = 0@SC@\n\tgba->memory.romMask = 0@SC@\n\tif (gba->memory.xram) {\n\t\tmappedMemoryFree(gba->memory.xram, GBA_SIZE_XRAM)@SC@\n\t\tgba->memory.xram = NULL@SC@\n\t}\n\tgba->memory.xramEnabled = false@SC@")
	# memory.c：窓の読み出し・バンク切り替えの書き込み・ステートへの保存
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/memory.c" "gba_memory_rombank.c"
		"#define IDLE_LOOP_THRESHOLD 10000"
		"// ROMs larger than 32MiB map their second half at 0x0A000000-0x0BFFFFFF\n#define GBA_ROM_MASK(MEM, N) ((((MEM)->romSize > GBA_SIZE_ROM0) ? (GBA_SIZE_ROM0 * 2) : GBA_SIZE_ROM0) - (N))\n\n// 128MiB ROM: the window at 0x0A000000-0x0BFFFFFF shows one of the 32MiB banks 1..3 (romBankAdd = (bank - 1) * 32MiB, 0 for ROMs up to 64MiB)\n#define GBA_ROM_BUF_SIZE(SIZE) (((SIZE) > GBA_SIZE_ROM0 * 2) ? (GBA_SIZE_ROM0 * 4) : (((SIZE) > GBA_SIZE_ROM0) ? (GBA_SIZE_ROM0 * 2) : GBA_SIZE_ROM0))\n#define GBA_ROM_OFF(MEM, ADDR, N) (((ADDR) & GBA_ROM_MASK(MEM, N)) + ((((ADDR) & GBA_ROM_MASK(MEM, N)) & 0x02000000) ? (MEM)->romBankAdd : 0))\n\n#define IDLE_LOOP_THRESHOLD 10000"
		"mappedMemoryFree(gba->memory.rom, gba->memory.romSize)@SC@"
		"mappedMemoryFree(gba->memory.rom, GBA_ROM_BUF_SIZE(gba->memory.romSize))@SC@"
		"\tGBAMemoryClearAGBPrint(gba)@SC@\n\n\tgba->memory.prefetch = false@SC@"
		"\tGBAMemoryClearAGBPrint(gba)@SC@\n\n\tgba->memory.romBankAdd = 0@SC@\n\tgba->memory.romKeySeq = 0@SC@\n\n\tgba->memory.prefetch = false@SC@"
		"if (newRegion < GBA_REGION_ROM0 || (address & (GBA_SIZE_ROM0 - 1)) < memory->romSize) {"
		"if (newRegion < GBA_REGION_ROM0 || (address & GBA_ROM_MASK(memory, 1)) < memory->romSize) {"
		"\t\tcpu->memory.activeRegion = memory->rom@SC@\n\t\tcpu->memory.activeMask = memory->romMask@SC@\n\t\tif ((address & (GBA_SIZE_ROM0 - 1)) < memory->romSize) {"
		"\t\tcpu->memory.activeRegion = (address & 0x02000000) ? memory->rom + (memory->romBankAdd >> 2) : memory->rom@SC@\n\t\tcpu->memory.activeMask = memory->romMask@SC@\n\t\tif ((address & GBA_ROM_MASK(memory, 1)) < memory->romSize) {"
		"if ((address & (GBA_SIZE_ROM0 - 4)) < memory->romSize)"
		"if ((address & GBA_ROM_MASK(memory, 4)) < memory->romSize)"
		"LOAD_32(value, address & (GBA_SIZE_ROM0 - 4), memory->rom)@SC@"
		"LOAD_32(value, GBA_ROM_OFF(memory, address, 4), memory->rom)@SC@"
		"if ((address & (GBA_SIZE_ROM0 - 2)) < memory->romSize) {\n\t\t\tLOAD_16(value, address & (GBA_SIZE_ROM0 - 2), memory->rom)@SC@"
		"if ((address & GBA_ROM_MASK(memory, 2)) < memory->romSize) {\n\t\t\tLOAD_16(value, GBA_ROM_OFF(memory, address, 2), memory->rom)@SC@"
		"if ((address & (GBA_SIZE_ROM0 - 1)) < memory->romSize) {\n\t\t\tvalue = ((uint8_t*) memory->rom)[address & (GBA_SIZE_ROM0 - 1)]@SC@"
		"if ((address & GBA_ROM_MASK(memory, 1)) < memory->romSize) {\n\t\t\tvalue = ((uint8_t*) memory->rom)[GBA_ROM_OFF(memory, address, 1)]@SC@"
		"void GBAStore16(struct ARMCore* cpu, uint32_t address, int16_t value, int* cycleCounter) {"
		"// 128MiB ROM bank switch (C0_DESIGN.md). Four consecutive 16-bit writes to GBA_ROM_BANK_REG:\n// 0xB128, 0x5A0E, n (1..3), ~n. Anything else restarts the sequence. Only for ROMs larger than 64MiB.\nstatic bool _romBankStore16(struct GBA* gba, uint32_t address, uint16_t value) {\n\tstruct GBAMemory* memory = &gba->memory@SC@\n\tif (memory->romSize <= GBA_SIZE_ROM0 * 2 || address != GBA_ROM_BANK_REG) {\n\t\treturn false@SC@\n\t}\n\tswitch (memory->romKeySeq) {\n\tcase 0:\n\t\tmemory->romKeySeq = value == GBA_ROM_BANK_KEY1 ? 1 : 0@SC@\n\t\tbreak@SC@\n\tcase 1:\n\t\tmemory->romKeySeq = value == GBA_ROM_BANK_KEY2 ? 2 : (value == GBA_ROM_BANK_KEY1 ? 1 : 0)@SC@\n\t\tbreak@SC@\n\tcase 2:\n\t\tmemory->romKeyVal = value@SC@\n\t\tmemory->romKeySeq = 3@SC@\n\t\tbreak@SC@\n\tdefault: {\n\t\tuint16_t bank = memory->romKeyVal@SC@\n\t\tmemory->romKeySeq = 0@SC@\n\t\tif (value == (uint16_t) ~bank && bank >= 1 && bank < memory->romSize / GBA_SIZE_ROM0) {\n\t\t\tmemory->romBankAdd = (bank - 1) * GBA_SIZE_ROM0@SC@\n\t\t\tif (memory->activeRegion == GBA_REGION_ROM1 || memory->activeRegion == GBA_REGION_ROM1_EX) {\n\t\t\t\tgba->cpu->memory.activeRegion = memory->rom + (memory->romBankAdd >> 2)@SC@\n\t\t\t}\n\t\t}\n\t\tbreak@SC@\n\t}\n\t}\n\treturn true@SC@\n}\n\nvoid GBAStore16(struct ARMCore* cpu, uint32_t address, int16_t value, int* cycleCounter) {"
		"\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad cartridge Store16: 0x%08X\", address)@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_ROM2_EX:"
		"\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad cartridge Store16: 0x%08X\", address)@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_ROM1_EX:\n\t\tif (_romBankStore16(gba, address, value)) {\n\t\t\tbreak@SC@\n\t\t}\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad cartridge Store16: 0x%08X\", address)@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_ROM2_EX:"
		"\t\tif ((address & (GBA_SIZE_ROM0 - 4)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & (GBA_SIZE_ROM0 - 4)) + 4@SC@"
		"\t\tif ((address & GBA_ROM_MASK((&gba->memory), 4)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & GBA_ROM_MASK((&gba->memory), 4)) + 4@SC@"
		"\t\tLOAD_32(oldValue, address & (GBA_SIZE_ROM0 - 4), gba->memory.rom)@SC@\n\t\tSTORE_32(value, address & (GBA_SIZE_ROM0 - 4), gba->memory.rom)@SC@"
		"\t\tLOAD_32(oldValue, address & GBA_ROM_MASK((&gba->memory), 4), gba->memory.rom)@SC@\n\t\tSTORE_32(value, address & GBA_ROM_MASK((&gba->memory), 4), gba->memory.rom)@SC@"
		"\t\tif ((address & (GBA_SIZE_ROM0 - 2)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & (GBA_SIZE_ROM0 - 2)) + 2@SC@"
		"\t\tif ((address & GBA_ROM_MASK((&gba->memory), 2)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & GBA_ROM_MASK((&gba->memory), 2)) + 2@SC@"
		"\t\tLOAD_16(oldValue, address & (GBA_SIZE_ROM0 - 2), gba->memory.rom)@SC@\n\t\tSTORE_16(value, address & (GBA_SIZE_ROM0 - 2), gba->memory.rom)@SC@"
		"\t\tLOAD_16(oldValue, address & GBA_ROM_MASK((&gba->memory), 2), gba->memory.rom)@SC@\n\t\tSTORE_16(value, address & GBA_ROM_MASK((&gba->memory), 2), gba->memory.rom)@SC@"
		"\t\tif ((address & (GBA_SIZE_ROM0 - 1)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & (GBA_SIZE_ROM0 - 2)) + 2@SC@"
		"\t\tif ((address & GBA_ROM_MASK((&gba->memory), 1)) >= gba->memory.romSize) {\n\t\t\tgba->memory.romSize = (address & GBA_ROM_MASK((&gba->memory), 2)) + 2@SC@"
		"\t\toldValue = ((int8_t*) memory->rom)[address & (GBA_SIZE_ROM0 - 1)]@SC@\n\t\t((int8_t*) memory->rom)[address & (GBA_SIZE_ROM0 - 1)] = value@SC@"
		"\t\toldValue = ((int8_t*) memory->rom)[address & GBA_ROM_MASK(memory, 1)]@SC@\n\t\t((int8_t*) memory->rom)[address & GBA_ROM_MASK(memory, 1)] = value@SC@"
		"void GBAMemorySerialize(const struct GBAMemory* memory, struct GBASerializedState* state) {\n\tmemcpy(state->wram, memory->wram, GBA_SIZE_EWRAM)@SC@\n\tmemcpy(state->iwram, memory->iwram, GBA_SIZE_IWRAM)@SC@\n}\n\nvoid GBAMemoryDeserialize(struct GBAMemory* memory, const struct GBASerializedState* state) {\n\tmemcpy(memory->wram, state->wram, GBA_SIZE_EWRAM)@SC@\n\tmemcpy(memory->iwram, state->iwram, GBA_SIZE_IWRAM)@SC@\n}"
		"void GBAMemorySerialize(const struct GBAMemory* memory, struct GBASerializedState* state) {\n\tstate->reserved[5] = memory->romBankAdd ? memory->romBankAdd / GBA_SIZE_ROM0 + 1 : 0@SC@\n\tmemcpy(state->wram, memory->wram, GBA_SIZE_EWRAM)@SC@\n\tmemcpy(state->iwram, memory->iwram, GBA_SIZE_IWRAM)@SC@\n}\n\nvoid GBAMemoryDeserialize(struct GBAMemory* memory, const struct GBASerializedState* state) {\n\tuint32_t bank = state->reserved[5]@SC@\n\tmemory->romBankAdd = (memory->romSize > GBA_SIZE_ROM0 * 2 && bank >= 1 && bank < memory->romSize / GBA_SIZE_ROM0) ? (bank - 1) * GBA_SIZE_ROM0 : 0@SC@\n\tmemory->romKeySeq = 0@SC@\n\tmemcpy(memory->wram, state->wram, GBA_SIZE_EWRAM)@SC@\n\tmemcpy(memory->iwram, state->iwram, GBA_SIZE_IWRAM)@SC@\n}"
		"\tvoid* newRom = anonymousMemoryMap(GBA_SIZE_ROM0)@SC@\n\tmemcpy(newRom, gba->memory.rom, gba->memory.romSize)@SC@\n\tmemset(((uint8_t*) newRom) + gba->memory.romSize, 0xFF, GBA_SIZE_ROM0 - gba->memory.romSize)@SC@"
		"\t// 64MiB ROMs need a 64MiB buffer\n\tsize_t romBufSize = GBA_ROM_BUF_SIZE(gba->memory.romSize)@SC@\n\tvoid* newRom = anonymousMemoryMap(romBufSize)@SC@\n\tmemcpy(newRom, gba->memory.rom, gba->memory.romSize)@SC@\n\tmemset(((uint8_t*) newRom) + gba->memory.romSize, 0xFF, romBufSize - gba->memory.romSize)@SC@"
		"\tif (memory->romSize == GBA_SIZE_ROM0) {\n\t\t_pristineCow(gba)@SC@\n\t\tSTORE_16(value, address & (GBA_SIZE_ROM0 - 2), memory->rom)@SC@"
		"\tif (memory->romSize == GBA_SIZE_ROM0) {\n\t\t_pristineCow(gba)@SC@\n\t\tSTORE_16(value, address & GBA_ROM_MASK(memory, 2), memory->rom)@SC@"
		"\tgba->memory.wram = 0@SC@\n\tgba->memory.iwram = 0@SC@\n\tgba->memory.rom = 0@SC@"
		"\tgba->memory.wram = 0@SC@\n\tgba->memory.iwram = 0@SC@\n\tgba->memory.xram = 0@SC@\n\tgba->memory.xramEnabled = false@SC@\n\tgba->memory.rom = 0@SC@"
		"\tmappedMemoryFree(gba->memory.wram, GBA_SIZE_EWRAM + GBA_SIZE_IWRAM)@SC@\n\tif (gba->memory.rom) {\n\t\tmappedMemoryFree(gba->memory.rom, GBA_ROM_BUF_SIZE(gba->memory.romSize))@SC@\n\t}"
		"\tmappedMemoryFree(gba->memory.wram, GBA_SIZE_EWRAM + GBA_SIZE_IWRAM)@SC@\n\tif (gba->memory.xram) {\n\t\tmappedMemoryFree(gba->memory.xram, GBA_SIZE_XRAM)@SC@\n\t\tgba->memory.xram = NULL@SC@\n\t}\n\tgba->memory.xramEnabled = false@SC@\n\tif (gba->memory.rom) {\n\t\tmappedMemoryFree(gba->memory.rom, GBA_ROM_BUF_SIZE(gba->memory.romSize))@SC@\n\t}"
		"\tif (gba->memory.iwram) {\n\t\tmemset(gba->memory.iwram, 0, GBA_SIZE_IWRAM)@SC@\n\t}"
		"\tif (gba->memory.iwram) {\n\t\tmemset(gba->memory.iwram, 0, GBA_SIZE_IWRAM)@SC@\n\t}\n\tif (gba->memory.xram) {\n\t\tmemset(gba->memory.xram, 0, GBA_SIZE_XRAM)@SC@\n\t}"
		"#define LOAD_IWRAM LOAD_32(value, address & (GBA_SIZE_IWRAM - 4), memory->iwram)@SC@"
		"#define LOAD_IWRAM LOAD_32(value, address & (GBA_SIZE_IWRAM - 4), memory->iwram)@SC@\n#define LOAD_XRAM LOAD_32(value, address & (GBA_SIZE_XRAM - 4), memory->xram)@SC@\n#define STORE_XRAM STORE_32(value, address & (GBA_SIZE_XRAM - 4), memory->xram)@SC@"
		"\tdefault:\n\t\tcpu->memory.accessSource = mACCESS_UNKNOWN@SC@\n\t\tmemory->activeRegion = -1@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (newRegion == GBA_REGION_XRAM && memory->xram) {\n\t\t\tcpu->memory.accessSource = mACCESS_PROGRAM@SC@\n\t\t\tcpu->memory.activeRegion = memory->xram@SC@\n\t\t\tcpu->memory.activeMask = GBA_SIZE_XRAM - 1@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tcpu->memory.accessSource = mACCESS_UNKNOWN@SC@\n\t\tmemory->activeRegion = -1@SC@"
		"\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load32: 0x%08X\", address)@SC@\n\t\tLOAD_BAD@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tLOAD_XRAM@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load32: 0x%08X\", address)@SC@\n\t\tLOAD_BAD@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load16: 0x%08X\", address)@SC@\n\t\tvalue = (GBALoadBad(cpu) >> ((address & 2) * 8)) & 0xFFFF@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tLOAD_16(value, address & (GBA_SIZE_XRAM - 2), memory->xram)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load16: 0x%08X\", address)@SC@\n\t\tvalue = (GBALoadBad(cpu) >> ((address & 2) * 8)) & 0xFFFF@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load8: 0x%08x\", address)@SC@\n\t\tvalue = (GBALoadBad(cpu) >> ((address & 3) * 8)) & 0xFF@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tvalue = ((uint8_t*) memory->xram)[address & (GBA_SIZE_XRAM - 1)]@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Load8: 0x%08x\", address)@SC@\n\t\tvalue = (GBALoadBad(cpu) >> ((address & 3) * 8)) & 0xFF@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tSTORE_BAD@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tSTORE_XRAM@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tSTORE_BAD@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Store16: 0x%08X\", address)@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tSTORE_16(value, address & (GBA_SIZE_XRAM - 2), memory->xram)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Store16: 0x%08X\", address)@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Store8: 0x%08X\", address)@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\t((int8_t*) memory->xram)[address & (GBA_SIZE_XRAM - 1)] = value@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tmLOG(GBA_MEM, GAME_ERROR, \"Bad memory Store8: 0x%08X\", address)@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_SRAM:\n\t\tvalue = GBALoad8(cpu, address, 0)@SC@\n\t\tvalue |= GBALoad8(cpu, address + 1, 0) << 8@SC@\n\t\tvalue |= GBALoad8(cpu, address + 2, 0) << 16@SC@\n\t\tvalue |= GBALoad8(cpu, address + 3, 0) << 24@SC@\n\t\tbreak@SC@\n\tdefault:"
		"\tcase GBA_REGION_SRAM:\n\t\tvalue = GBALoad8(cpu, address, 0)@SC@\n\t\tvalue |= GBALoad8(cpu, address + 1, 0) << 8@SC@\n\t\tvalue |= GBALoad8(cpu, address + 2, 0) << 16@SC@\n\t\tvalue |= GBALoad8(cpu, address + 3, 0) << 24@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (gba->memory.xram) {\n\t\t\tvalue = GBALoad32(cpu, address, 0)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\tcase GBA_REGION_SRAM:\n\t\tvalue = GBALoad8(cpu, address, 0)@SC@\n\t\tvalue |= GBALoad8(cpu, address + 1, 0) << 8@SC@\n\t\tbreak@SC@\n\tdefault:"
		"\tcase GBA_REGION_SRAM:\n\t\tvalue = GBALoad8(cpu, address, 0)@SC@\n\t\tvalue |= GBALoad8(cpu, address + 1, 0) << 8@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (gba->memory.xram) {\n\t\t\tvalue = GBALoad16(cpu, address, 0)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\t\tvalue = GBAView16(cpu, address) >> ((address & 1) * 8)@SC@\n\t\tbreak@SC@\n\tdefault:"
		"\t\tvalue = GBAView16(cpu, address) >> ((address & 1) * 8)@SC@\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (gba->memory.xram) {\n\t\t\tvalue = GBALoad8(cpu, address, 0)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\t\t\tSTORE_32(value, address & (GBA_SIZE_SRAM - 4), memory->savedata.data)@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tdefault:"
		"\t\t\tSTORE_32(value, address & (GBA_SIZE_SRAM - 4), memory->savedata.data)@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tLOAD_32(oldValue, address & (GBA_SIZE_XRAM - 4), memory->xram)@SC@\n\t\t\tSTORE_32(value, address & (GBA_SIZE_XRAM - 4), memory->xram)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\t\t\tSTORE_16(value, address & (GBA_SIZE_SRAM - 2), memory->savedata.data)@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tdefault:"
		"\t\t\tSTORE_16(value, address & (GBA_SIZE_SRAM - 2), memory->savedata.data)@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tLOAD_16(oldValue, address & (GBA_SIZE_XRAM - 2), memory->xram)@SC@\n\t\t\tSTORE_16(value, address & (GBA_SIZE_XRAM - 2), memory->xram)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\t\t\t((int8_t*) memory->savedata.data)[address & (GBA_SIZE_SRAM - 1)] = value@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tdefault:"
		"\t\t\t((int8_t*) memory->savedata.data)[address & (GBA_SIZE_SRAM - 1)] = value@SC@\n\t\t} else {\n\t\t\tmLOG(GBA_MEM, GAME_ERROR, \"Writing to non-existent SRAM: 0x%08X\", address)@SC@\n\t\t}\n\t\tbreak@SC@\n\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\toldValue = ((int8_t*) memory->xram)[address & (GBA_SIZE_XRAM - 1)]@SC@\n\t\t\t((int8_t*) memory->xram)[address & (GBA_SIZE_XRAM - 1)] = value@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:"
		"\tdefault:\n\t\tLDM_LOOP(LOAD_BAD)@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tLDM_LOOP(LOAD_XRAM)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tLDM_LOOP(LOAD_BAD)@SC@\n\t\tbreak@SC@"
		"\tdefault:\n\t\tSTM_LOOP(STORE_BAD)@SC@\n\t\tbreak@SC@"
		"\tcase GBA_REGION_XRAM:\n\t\tif (memory->xram) {\n\t\t\tSTM_LOOP(STORE_XRAM)@SC@\n\t\t\tbreak@SC@\n\t\t}\n\t// Fall through\n\tdefault:\n\t\tSTM_LOOP(STORE_BAD)@SC@\n\t\tbreak@SC@")
	# savedata.c：Flash のバンク 2 以上への書き込みでだけ広がるセーブ拡張
	mgba_replace_source_chained(${MGBA_SRC_DIR} "src/gba/savedata.c" "gba_savedata_flashid.c" "gba_savedata_rombank.c"
		"static void _flashSwitchBank(struct GBASavedata* savedata, int bank)@SC@\nstatic void _flashErase(struct GBASavedata* savedata)@SC@"
		"static void _flashSwitchBank(struct GBASavedata* savedata, int bank)@SC@\nstatic bool _flashExtend(struct GBASavedata* savedata, size_t target)@SC@\nstatic size_t _flashExtDataEnd(off_t end)@SC@\nstatic size_t _flashCapacity(const struct GBASavedata* savedata)@SC@\nstatic size_t _flashTierForSize(off_t end)@SC@\nstatic void _flashMaterialize(struct GBASavedata* savedata)@SC@\n\n// Reads of a bank beyond the data held see erased flash from here@SC@ the data grows on the first write\nstatic uint8_t _erasedBank[0x10000]@SC@\nstatic void _flashErase(struct GBASavedata* savedata)@SC@"
		"\tsavedata->dirty = 0@SC@\n\tsavedata->dirtAge = 0@SC@\n\tsavedata->dust.name = \"GBA Savedata Settling\"@SC@"
		"\tsavedata->dirty = 0@SC@\n\tsavedata->dirtAge = 0@SC@\n\tsavedata->flashExt = false@SC@\n\tsavedata->flashExtSize = 0@SC@\n\tsavedata->pendingBank = -1@SC@\n\tsavedata->dust.name = \"GBA Savedata Settling\"@SC@"
		"\t\tcase GBA_SAVEDATA_FLASH1M:\n\t\t\tmappedMemoryFree(savedata->data, GBA_SIZE_FLASH1M)@SC@\n\t\t\tbreak@SC@"
		"\t\tcase GBA_SAVEDATA_FLASH1M:\n\t\t\tmappedMemoryFree(savedata->data, GBA_SIZE_FLASH_EXT)@SC@\n\t\t\tbreak@SC@"
		"\tsavedata->data = 0@SC@\n\tsavedata->type = GBA_SAVEDATA_AUTODETECT@SC@\n}"
		"\tsavedata->data = 0@SC@\n\tsavedata->type = GBA_SAVEDATA_AUTODETECT@SC@\n\tsavedata->flashExt = false@SC@\n\tsavedata->flashExtSize = 0@SC@\n\tsavedata->pendingBank = -1@SC@\n}"
		"return out->write(out, savedata->data, GBA_SIZE_FLASH1M) == GBA_SIZE_FLASH1M@SC@"
		"return out->write(out, savedata->data, GBASavedataSize(savedata)) == (ssize_t) GBASavedataSize(savedata)@SC@"
		"\tcase GBA_SAVEDATA_FLASH1M:\n\t\treturn GBA_SIZE_FLASH1M@SC@"
		"\tcase GBA_SAVEDATA_FLASH1M:\n\t\treturn _flashCapacity(savedata)@SC@"
		"\t\tif (!in || savedata->type == GBA_SAVEDATA_FORCE_NONE) {\n\t\t\treturn false@SC@\n\t\t}\n\t\tssize_t size = GBASavedataSize(savedata)@SC@\n\t\tin->seek(in, 0, SEEK_SET)@SC@\n\t\treturn in->read(in, savedata->data, size) == size@SC@"
		"\t\tif (!in || savedata->type == GBA_SAVEDATA_FORCE_NONE) {\n\t\t\treturn false@SC@\n\t\t}\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\t\t// Grow only as far as the save being loaded needs (a 128KiB save, with or without the RTC footer, stays as it is)\n\t\t\tsize_t tier = _flashTierForSize(in->size(in))@SC@\n\t\t\tif (tier > (savedata->flashExt ? savedata->flashExtSize : 0)) {\n\t\t\t\t_flashExtend(savedata, tier)@SC@\n\t\t\t}\n\t\t}\n\t\tssize_t size = GBASavedataSize(savedata)@SC@\n\t\tin->seek(in, 0, SEEK_SET)@SC@\n\t\tif (savedata->flashExt) {\n\t\t\t// An older or smaller save fills the start@SC@ the rest stays erased\n\t\t\tssize_t dataEnd = _flashExtDataEnd(in->size(in))@SC@\n\t\t\tif (dataEnd > size) {\n\t\t\t\tdataEnd = size@SC@\n\t\t\t}\n\t\t\tif (dataEnd < size) {\n\t\t\t\tmemset(&savedata->data[dataEnd], 0xFF, size - dataEnd)@SC@\n\t\t\t}\n\t\t\treturn in->read(in, savedata->data, dataEnd) == dataEnd@SC@\n\t\t}\n\t\treturn in->read(in, savedata->data, size) == size@SC@"
		"\toff_t end@SC@\n\tif (!savedata->vf) {\n\t\tend = 0@SC@\n\t\tsavedata->data = anonymousMemoryMap(GBA_SIZE_FLASH1M)@SC@\n\t} else {\n\t\tend = savedata->vf->size(savedata->vf)@SC@\n\t\tif (end < flashSize) {\n\t\t\tsavedata->vf->truncate(savedata->vf, flashSize)@SC@\n\t\t}\n\t\tsavedata->data = savedata->vf->map(savedata->vf, flashSize, savedata->mapMode)@SC@\n\t}\n\n\tsavedata->currentBank = savedata->data@SC@\n\tif (end < GBA_SIZE_FLASH512) {\n\t\tmemset(&savedata->data[end], 0xFF, flashSize - end)@SC@\n\t}"
		"\toff_t end@SC@\n\tsavedata->flashExt = false@SC@\n\tsavedata->flashExtSize = 0@SC@\n\tsavedata->pendingBank = -1@SC@\n\tif (!savedata->vf) {\n\t\tend = 0@SC@\n\t\tsavedata->data = anonymousMemoryMap(GBA_SIZE_FLASH_EXT)@SC@\n\t\tmemset(&savedata->data[GBA_SIZE_FLASH1M], 0xFF, GBA_SIZE_FLASH_EXT - GBA_SIZE_FLASH1M)@SC@\n\t} else {\n\t\tend = savedata->vf->size(savedata->vf)@SC@\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M && end >= GBA_SIZE_FLASH_EXT_6M) {\n\t\t\t// A save that already holds the extension: 6MB stays 6MB, 16MB is 16MB\n\t\t\tsavedata->flashExt = true@SC@\n\t\t\tsavedata->flashExtSize = end >= GBA_SIZE_FLASH_EXT ? GBA_SIZE_FLASH_EXT : GBA_SIZE_FLASH_EXT_6M@SC@\n\t\t\tflashSize = savedata->flashExtSize@SC@\n\t\t}\n\t\tif (end < flashSize) {\n\t\t\tsavedata->vf->truncate(savedata->vf, flashSize)@SC@\n\t\t}\n\t\tsavedata->data = savedata->vf->map(savedata->vf, flashSize, savedata->mapMode)@SC@\n\t\tif (savedata->flashExt && end < flashSize) {\n\t\t\tmemset(&savedata->data[end], 0xFF, flashSize - end)@SC@\n\t\t}\n\t}\n\n\tsavedata->currentBank = savedata->data@SC@\n\tif (end < GBA_SIZE_FLASH512) {\n\t\tmemset(&savedata->data[end], 0xFF, flashSize - end)@SC@\n\t}\n\tif (savedata->type == GBA_SAVEDATA_FLASH1M && !savedata->flashExt && end >= GBA_SIZE_FLASH_EXT_1M) {\n\t\t// A save of the earlier 1MiB extension\n\t\t_flashExtend(savedata, GBA_SIZE_FLASH_EXT_6M)@SC@\n\t}"
		"\t\tcase FLASH_COMMAND_PROGRAM:\n\t\t\tsavedata->dirty |= mSAVEDATA_DIRT_NEW@SC@"
		"\t\tcase FLASH_COMMAND_PROGRAM:\n\t\t\t_flashMaterialize(savedata)@SC@\n\t\t\tif (savedata->pendingBank >= 0) {\n\t\t\t\t// The data could not grow: the write is lost\n\t\t\t\tsavedata->command = FLASH_COMMAND_NONE@SC@\n\t\t\t\tbreak@SC@\n\t\t\t}\n\t\t\tsavedata->dirty |= mSAVEDATA_DIRT_NEW@SC@"
		"if (address == 0 && value < 2) {"
		"if (address == 0) { // banks 2 and up: flash extension (the bank number is one byte: up to 256 banks)"
		"\tint bank = 0@SC@\n\tif ((savedata->vf->size(savedata->vf) & 0xFF) != sizeof(buffer)) {\n\t\t// Writing past the end of the file can invalidate the file mapping\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\t\tbank = savedata->currentBank == &savedata->data[0x10000]@SC@\n\t\t}\n\t\tsavedata->vf->unmap(savedata->vf, savedata->data, size)@SC@\n\t\tsavedata->data = NULL@SC@\n\t}\n\tsavedata->vf->write(savedata->vf, &buffer, sizeof(buffer))@SC@\n\tif (!savedata->data) {\n\t\tsavedata->data = savedata->vf->map(savedata->vf, size, MAP_WRITE)@SC@\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\t\tsavedata->currentBank = &savedata->data[bank << 16]@SC@\n\t\t} else if (savedata->type == GBA_SAVEDATA_FLASH512) {"
		"\tsize_t bankOffset = 0@SC@\n\tbool virtualBank = savedata->pendingBank >= 0@SC@\n\tif ((savedata->vf->size(savedata->vf) & 0xFF) != sizeof(buffer)) {\n\t\t// Writing past the end of the file can invalidate the file mapping\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M && savedata->currentBank && !virtualBank) {\n\t\t\tbankOffset = savedata->currentBank - savedata->data@SC@\n\t\t}\n\t\tsavedata->vf->unmap(savedata->vf, savedata->data, size)@SC@\n\t\tsavedata->data = NULL@SC@\n\t}\n\tsavedata->vf->write(savedata->vf, &buffer, sizeof(buffer))@SC@\n\tif (!savedata->data) {\n\t\tsavedata->data = savedata->vf->map(savedata->vf, size, MAP_WRITE)@SC@\n\t\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\t\tif (!virtualBank) {\n\t\t\t\tsavedata->currentBank = &savedata->data[bankOffset]@SC@\n\t\t\t}\n\t\t} else if (savedata->type == GBA_SAVEDATA_FLASH512) {"
		"\tSTORE_16(savedata->settling, 0, &state->savedata.settlingSector)@SC@\n\n}"
		"\tSTORE_16(savedata->settling, 0, &state->savedata.settlingSector)@SC@\n\tuint16_t bank = 0@SC@\n\tif (savedata->pendingBank >= 0) {\n\t\tbank = savedata->pendingBank@SC@\n\t} else if (savedata->data && savedata->currentBank) {\n\t\tbank = (savedata->currentBank - savedata->data) >> 16@SC@\n\t}\n\tSTORE_16(bank >= 2 ? bank : 0, 0, &state->savedata.reserved)@SC@\n}"
		"\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\t_flashSwitchBank(savedata, GBASerializedSavedataFlagsGetFlashBank(flags))@SC@\n\t}"
		"\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\tuint16_t bank@SC@\n\t\tLOAD_16(bank, 0, &state->savedata.reserved)@SC@\n\t\t_flashSwitchBank(savedata, bank >= 2 && bank < GBA_FLASH_EXT_BANKS ? bank : GBASerializedSavedataFlagsGetFlashBank(flags))@SC@\n\t}"
		"void _flashSwitchBank(struct GBASavedata* savedata, int bank) {"
		"static void _flashSwitchBank(struct GBASavedata* savedata, int bank) {"
		"\tsavedata->currentBank = &savedata->data[bank << 16]@SC@\n}\n\nvoid _flashErase(struct GBASavedata* savedata) {"
		"\tif (bank >= GBA_FLASH_EXT_BANKS) {\n\t\tbank &= 1@SC@\n\t}\n\tif (bank >= 2 && savedata->type == GBA_SAVEDATA_FLASH1M && ((size_t) bank << 16) >= _flashCapacity(savedata)) {\n\t\t// Beyond the data held: reads see erased flash, and the save grows on the first write\n\t\tmemset(_erasedBank, 0xFF, sizeof(_erasedBank))@SC@\n\t\tsavedata->pendingBank = bank@SC@\n\t\tsavedata->currentBank = _erasedBank@SC@\n\t\treturn@SC@\n\t}\n\tif (bank >= 2 && savedata->type != GBA_SAVEDATA_FLASH1M) {\n\t\tbank &= 1@SC@\n\t}\n\tsavedata->pendingBank = -1@SC@\n\tsavedata->currentBank = &savedata->data[(size_t) bank << 16]@SC@\n}\n\n// Size of the flash data held now\nstatic size_t _flashCapacity(const struct GBASavedata* savedata) {\n\treturn savedata->flashExt ? savedata->flashExtSize : GBA_SIZE_FLASH1M@SC@\n}\n\n// Extension size a save file of the given size holds (0: none@SC@ a 1MiB file is brought up to 6MB)\nstatic size_t _flashTierForSize(off_t end) {\n\tif (end >= GBA_SIZE_FLASH_EXT) {\n\t\treturn GBA_SIZE_FLASH_EXT@SC@\n\t}\n\tif (end >= GBA_SIZE_FLASH_EXT_1M) {\n\t\treturn GBA_SIZE_FLASH_EXT_6M@SC@\n\t}\n\treturn 0@SC@\n}\n\n// End of the flash data held in a save file of the given size (the RTC footer may follow it)\nstatic size_t _flashExtDataEnd(off_t end) {\n\tif (end >= GBA_SIZE_FLASH_EXT) {\n\t\treturn GBA_SIZE_FLASH_EXT@SC@\n\t}\n\tif (end >= GBA_SIZE_FLASH_EXT_6M) {\n\t\treturn GBA_SIZE_FLASH_EXT_6M@SC@\n\t}\n\tif (end >= GBA_SIZE_FLASH_EXT_1M) {\n\t\treturn GBA_SIZE_FLASH_EXT_1M@SC@\n\t}\n\treturn end >= GBA_SIZE_FLASH1M ? GBA_SIZE_FLASH1M : (size_t) end@SC@\n}\n\n// The game writes to a bank beyond the data held: grow the save to hold it\nstatic void _flashMaterialize(struct GBASavedata* savedata) {\n\tif (savedata->pendingBank < 0) {\n\t\treturn@SC@\n\t}\n\t_flashExtend(savedata, savedata->pendingBank < GBA_FLASH_EXT_6M_BANKS ? GBA_SIZE_FLASH_EXT_6M : GBA_SIZE_FLASH_EXT)@SC@\n}\n\n// Flash extension: grow the flash to the target size (6MB = 96 banks, or 16MB = 256 banks of 64KB).\n// Real carts only have banks 0 and 1, so a game only uses banks 2 and up on this build of mGBA.\n// The existing data is never rewritten: the new part is appended as erased flash first and the RTC footer\n// is moved last, so a stop in the middle still leaves the old save readable.\nstatic bool _flashExtend(struct GBASavedata* savedata, size_t target) {\n\tif (savedata->type != GBA_SAVEDATA_FLASH1M) {\n\t\treturn false@SC@\n\t}\n\tsize_t current = savedata->flashExt ? savedata->flashExtSize : 0@SC@\n\tif (target <= current) {\n\t\treturn true@SC@\n\t}\n\tmLOG(GBA_SAVE, INFO, \"Extending flash to %uMB\", (unsigned) (target >> 20))@SC@\n\tsize_t oldSize = _flashCapacity(savedata)@SC@\n\tsize_t bankOffset = (savedata->pendingBank < 0 && savedata->currentBank) ? savedata->currentBank - savedata->data : 0@SC@\n\tif (savedata->vf) {\n\t\toff_t end = savedata->vf->size(savedata->vf)@SC@\n\t\tsize_t dataEnd = _flashExtDataEnd(end)@SC@\n\t\tuint8_t footer[sizeof(struct GBASavedataRTCBuffer)]@SC@\n\t\tuint8_t erased[4096]@SC@\n\t\tmemset(erased, 0xFF, sizeof(erased))@SC@\n\t\tbool hasFooter = false@SC@\n\t\tbool ok = true@SC@\n\t\tsavedata->vf->unmap(savedata->vf, savedata->data, oldSize)@SC@\n\t\tif (end < (off_t) target) {\n\t\t\tif ((size_t) end == dataEnd + sizeof(footer)) {\n\t\t\t\t// The RTC footer sits right after the flash data\n\t\t\t\tsavedata->vf->seek(savedata->vf, dataEnd, SEEK_SET)@SC@\n\t\t\t\thasFooter = savedata->vf->read(savedata->vf, footer, sizeof(footer)) == sizeof(footer)@SC@\n\t\t\t}\n\t\t\t// 1. Append erased flash up to the new size (the old footer stays where it is)\n\t\t\tsavedata->vf->seek(savedata->vf, end, SEEK_SET)@SC@\n\t\t\tfor (off_t pos = end@SC@ ok && pos < (off_t) target@SC@) {\n\t\t\t\tsize_t chunk = target - pos < sizeof(erased) ? target - pos : sizeof(erased)@SC@\n\t\t\t\tok = savedata->vf->write(savedata->vf, erased, chunk) == (ssize_t) chunk@SC@\n\t\t\t\tpos += chunk@SC@\n\t\t\t}\n\t\t\t// 2. The footer goes after the new end\n\t\t\tif (ok && hasFooter) {\n\t\t\t\tok = savedata->vf->write(savedata->vf, footer, sizeof(footer)) == sizeof(footer)@SC@\n\t\t\t}\n\t\t\t// 3. The old footer position becomes erased flash\n\t\t\tif (ok && (size_t) end > dataEnd) {\n\t\t\t\tsavedata->vf->seek(savedata->vf, dataEnd, SEEK_SET)@SC@\n\t\t\t\tok = savedata->vf->write(savedata->vf, erased, end - dataEnd) == end - (off_t) dataEnd@SC@\n\t\t\t}\n\t\t}\n\t\tif (ok) {\n\t\t\tsavedata->data = savedata->vf->map(savedata->vf, target, savedata->mapMode)@SC@\n\t\t\tok = savedata->data != NULL@SC@\n\t\t}\n\t\tif (!ok) {\n\t\t\tmLOG(GBA_SAVE, WARN, \"Could not extend flash\")@SC@\n\t\t\tsavedata->data = savedata->vf->map(savedata->vf, oldSize, savedata->mapMode)@SC@\n\t\t\tif (savedata->pendingBank < 0 && savedata->data) {\n\t\t\t\tsavedata->currentBank = &savedata->data[bankOffset]@SC@\n\t\t\t}\n\t\t\treturn false@SC@\n\t\t}\n\t}\n\tsavedata->flashExt = true@SC@\n\tsavedata->flashExtSize = target@SC@\n\tif (savedata->pendingBank >= 0 && ((size_t) savedata->pendingBank << 16) < target) {\n\t\tbankOffset = (size_t) savedata->pendingBank << 16@SC@\n\t\tsavedata->pendingBank = -1@SC@\n\t}\n\tif (savedata->pendingBank < 0) {\n\t\tsavedata->currentBank = &savedata->data[bankOffset]@SC@\n\t}\n\tsavedata->dirty |= mSAVEDATA_DIRT_NEW@SC@\n\tmCALLBACKS_INVOKE(savedata->p, memoryBlocksChanged)@SC@\n\treturn true@SC@\n}\n\nvoid _flashErase(struct GBASavedata* savedata) {"
		"\tsize_t size = GBA_SIZE_FLASH512@SC@\n\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\tsize = GBA_SIZE_FLASH1M@SC@\n\t}"
		"\tsize_t size = GBA_SIZE_FLASH512@SC@\n\tif (savedata->type == GBA_SAVEDATA_FLASH1M) {\n\t\tsize = _flashCapacity(savedata)@SC@\n\t}"
		"\tmemset(&savedata->currentBank[sectorStart & ~(size - 1)], 0xFF, size)@SC@"
		"\tif (savedata->pendingBank < 0) {\n\t\t// A bank beyond the data held is already erased\n\t\tmemset(&savedata->currentBank[sectorStart & ~(size - 1)], 0xFF, size)@SC@\n\t}")
	# dma.c：追加 RAM があるときだけ、DMA の読み出し元として認める
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/dma.c" "gba_dma_xram.c"
		"\tif (!_isValidDMASAD(dma, address)) {\n\t\tmLOG(GBA_DMA, GAME_ERROR, \"Invalid DMA source address: 0x%08X\", address)@SC@\n\t}"
		"\tif (!_isValidDMASAD(dma, address) && !(memory->xramEnabled && address >= GBA_BASE_XRAM)) {\n\t\tmLOG(GBA_DMA, GAME_ERROR, \"Invalid DMA source address: 0x%08X\", address)@SC@\n\t}"
		"source >= GBA_BASE_EWRAM) {"
		"source >= GBA_BASE_EWRAM || (memory->xramEnabled && source >= GBA_BASE_XRAM)) {")
	# core.c：ステートの追加データに追加 RAM を出し入れする（追加 RAM があるときだけ）
	mgba_replace_source(${MGBA_SRC_DIR} "src/gba/core.c" "gba_core_xram.c"
		"\tstruct GBA* gba = core->board@SC@\n\tstruct mStateExtdataItem item@SC@\n\tbool ok = true@SC@\n\tif (mStateExtdataGet(extdata, EXTDATA_SUBSYSTEM_START + GBA_SUBSYSTEM_VIDEO_RENDERER, &item)) {"
		"\tstruct GBA* gba = core->board@SC@\n\tstruct mStateExtdataItem item@SC@\n\tbool ok = true@SC@\n\tif (gba->memory.xram) {\n\t\t// extra RAM: the state holds the used part@SC@ the rest is zero\n\t\tmemset(gba->memory.xram, 0, GBA_SIZE_XRAM)@SC@\n\t\tif (mStateExtdataGet(extdata, EXTDATA_SUBSYSTEM_START + GBA_SUBSYSTEM_XRAM, &item) && item.data) {\n\t\t\tsize_t size = (size_t) item.size < GBA_SIZE_XRAM ? (size_t) item.size : GBA_SIZE_XRAM@SC@\n\t\t\tmemcpy(gba->memory.xram, item.data, size)@SC@\n\t\t}\n\t}\n\tif (mStateExtdataGet(extdata, EXTDATA_SUBSYSTEM_START + GBA_SUBSYSTEM_VIDEO_RENDERER, &item)) {"
		"\tstruct GBA* gba = core->board@SC@\n\tvoid* buffer = NULL@SC@\n\tsize_t size = 0@SC@\n\tgba->video.renderer->saveState(gba->video.renderer, &buffer, &size)@SC@"
		"\tstruct GBA* gba = core->board@SC@\n\tvoid* buffer = NULL@SC@\n\tsize_t size = 0@SC@\n\tif (gba->memory.xram) {\n\t\t// extra RAM: store up to the last 4KB page that is not all zero\n\t\tconst uint8_t* x = (const uint8_t*) gba->memory.xram@SC@\n\t\tsize_t used = GBA_SIZE_XRAM@SC@\n\t\twhile (used > 0) {\n\t\t\tsize_t i@SC@\n\t\t\tbool zero = true@SC@\n\t\t\tfor (i = used - 0x1000@SC@ i < used@SC@ i += 4) {\n\t\t\t\tif (*(const uint32_t*) &x[i]) {\n\t\t\t\t\tzero = false@SC@\n\t\t\t\t\tbreak@SC@\n\t\t\t\t}\n\t\t\t}\n\t\t\tif (!zero) {\n\t\t\t\tbreak@SC@\n\t\t\t}\n\t\t\tused -= 0x1000@SC@\n\t\t}\n\t\tif (used > 0) {\n\t\t\tstruct mStateExtdataItem item@SC@\n\t\t\titem.size = used@SC@\n\t\t\titem.data = malloc(used)@SC@\n\t\t\titem.clean = free@SC@\n\t\t\tmemcpy(item.data, x, used)@SC@\n\t\t\tmStateExtdataPut(extdata, EXTDATA_SUBSYSTEM_START + GBA_SUBSYSTEM_XRAM, &item)@SC@\n\t\t}\n\t}\n\tgba->video.renderer->saveState(gba->video.renderer, &buffer, &size)@SC@")
endfunction()
