/* mapcap.h の当方版。原本 mapcap.h は MapCapture 全体を宣言するが、
 * profiles.c の実装部が使うのは mapcap_alt_view（第2画面の出し分け
 * GEN-14: ロゴを出すかゲームの絵を出すか）のみ。当方のパネル側の
 * 状態に接続する。 */
#ifndef GBADS_SHIM_MAPCAP_H
#define GBADS_SHIM_MAPCAP_H

#include "emu.h"

int mapcap_alt_view(void);

#endif
