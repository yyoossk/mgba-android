/* Copyright (c) 2013-2017 Jeffrey Pfau
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
#include <mgba/internal/gba/sio/dolphin.h>

#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/io.h>

#define BITS_PER_SECOND 115200 // This is wrong, but we need to maintain compat for the time being
#define CYCLES_PER_BIT (GBA_ARM7TDMI_FREQUENCY / BITS_PER_SECOND)
#define CLOCK_GRAIN (CYCLES_PER_BIT * 8)
#define CLOCK_WAIT 500

const uint16_t DOLPHIN_CLOCK_PORT = 49420;
const uint16_t DOLPHIN_DATA_PORT = 54970;

enum {
	WAIT_FOR_FIRST_CLOCK = 0,
	WAIT_FOR_CLOCK,
	WAIT_FOR_COMMAND,
};

static bool GBASIODolphinInit(struct GBASIODriver* driver);
static bool GBASIODolphinLoad(struct GBASIODriver* driver);
static bool GBASIODolphinUnload(struct GBASIODriver* driver);
static void GBASIODolphinProcessEvents(struct mTiming* timing, void* context, uint32_t cyclesLate);

static int32_t _processCommand(struct GBASIODolphin* dol, uint32_t cyclesLate);
static void _flush(struct GBASIODolphin* dol);

void GBASIODolphinCreate(struct GBASIODolphin* dol) {
	GBASIOJOYCreate(&dol->d);
	dol->d.init = GBASIODolphinInit;
	dol->d.load = GBASIODolphinLoad;
	dol->d.unload = GBASIODolphinUnload;
	dol->event.context = dol;
	dol->event.name = "GB SIO Lockstep";
	dol->event.callback = GBASIODolphinProcessEvents;
	dol->event.priority = 0x80;

	dol->data = INVALID_SOCKET;
	dol->clock = INVALID_SOCKET;
	dol->active = false;
	dol->clockGot = 0;
	dol->dataGot = 0;
}

void GBASIODolphinDestroy(struct GBASIODolphin* dol) {
	if (!SOCKET_FAILED(dol->data)) {
		SocketClose(dol->data);
		dol->data = INVALID_SOCKET;
	}

	if (!SOCKET_FAILED(dol->clock)) {
		SocketClose(dol->clock);
		dol->clock = INVALID_SOCKET;
	}
}

bool GBASIODolphinConnect(struct GBASIODolphin* dol, const struct Address* address, short dataPort, short clockPort) {
	if (!SOCKET_FAILED(dol->data)) {
		SocketClose(dol->data);
		dol->data = INVALID_SOCKET;
	}
	if (!dataPort) {
		dataPort = DOLPHIN_DATA_PORT;
	}

	if (!SOCKET_FAILED(dol->clock)) {
		SocketClose(dol->clock);
		dol->clock = INVALID_SOCKET;
	}
	if (!clockPort) {
		clockPort = DOLPHIN_CLOCK_PORT;
	}

	dol->data = SocketConnectTCP(dataPort, address);
	if (SOCKET_FAILED(dol->data)) {
		return false;
	}

	dol->clock = SocketConnectTCP(clockPort, address);
	if (SOCKET_FAILED(dol->clock)) {
		SocketClose(dol->data);
		dol->data = INVALID_SOCKET;
		return false;
	}

	SocketSetBlocking(dol->data, false);
	SocketSetBlocking(dol->clock, false);
	SocketSetTCPPush(dol->data, true);
	return true;
}

static bool GBASIODolphinInit(struct GBASIODriver* driver) {
	struct GBASIODolphin* dol = (struct GBASIODolphin*) driver;
	dol->active = false;
	dol->clockSlice = 0;
	dol->state = WAIT_FOR_FIRST_CLOCK;
	_flush(dol);
	return true;
}

static bool GBASIODolphinLoad(struct GBASIODriver* driver) {
	struct GBASIODolphin* dol = (struct GBASIODolphin*) driver;
	dol->active = true;
	_flush(dol);
	mTimingDeschedule(&dol->d.p->p->timing, &dol->event);
	mTimingSchedule(&dol->d.p->p->timing, &dol->event, 0);
	return true;
}

static bool GBASIODolphinUnload(struct GBASIODriver* driver) {
	struct GBASIODolphin* dol = (struct GBASIODolphin*) driver;
	dol->active = false;
	return true;
}

void GBASIODolphinProcessEvents(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	struct GBASIODolphin* dol = context;
	if (SOCKET_FAILED(dol->data)) {
		return;
	}

	dol->clockSlice -= cyclesLate;

	int32_t nextEvent = CLOCK_GRAIN;
	switch (dol->state) {
	case WAIT_FOR_FIRST_CLOCK:
		dol->clockSlice = 0;
		// Fall through
	case WAIT_FOR_CLOCK:
		if (dol->clockSlice < 0) {
			Socket r = dol->clock;
			SocketPoll(1, &r, 0, 0, CLOCK_WAIT);
		}
		// The 4-byte clock value may arrive split across TCP segments.
		// Keep any partial bytes in dol->clockBuf and continue from there
		// next time; consuming and discarding them (the original code)
		// permanently misaligned every subsequent clock value.
		while (dol->clockGot < 4) {
			int gotten = SocketRecv(dol->clock, &dol->clockBuf[dol->clockGot], 4 - dol->clockGot);
			if (gotten <= 0) {
				break;
			}
			dol->clockGot += (size_t) gotten;
		}
		if (dol->clockGot == 4) {
			int32_t clockSlice;
			memcpy(&clockSlice, dol->clockBuf, 4);
			dol->clockGot = 0;
			clockSlice = ntohl(clockSlice);
			dol->clockSlice += clockSlice;
			dol->state = WAIT_FOR_COMMAND;
			nextEvent = 0;
		}
		// Fall through
	case WAIT_FOR_COMMAND:
		if (dol->clockSlice < -VIDEO_TOTAL_LENGTH * 4) {
			Socket r = dol->data;
			SocketPoll(1, &r, 0, 0, CLOCK_WAIT);
		}
		if (_processCommand(dol, cyclesLate) >= 0) {
			dol->state = WAIT_FOR_CLOCK;
			nextEvent = CLOCK_GRAIN;
		}
		break;
	}

	dol->clockSlice -= nextEvent;
	mTimingSchedule(timing, &dol->event, nextEvent);
}

// Per-socket cap on how much _flush discards in one call (audit round 5,
// R5-D1). The sockets are non-blocking, so the uncapped loops below only
// exited once the peer stopped sending: a peer that keeps sending at or
// above the drain rate held _flush forever -- on the Init path with
// coreLock held by the connect thread, on the Load path on the emulation
// thread itself. A byte cap needs no wall clock (this file/core layer has
// no monotonic-clock helper in use) and bounds the loop directly.
// Size rationale: the link rate defined above is BITS_PER_SECOND (115200),
// i.e. at most 14400 bytes/s per port of protocol traffic, so 1 MiB is
// about 72.8 seconds' worth of traffic at the theoretical maximum rate --
// far more stale input than a legitimate Dolphin can have queued at
// connect time or across a mode switch, so a legitimate peer always drains
// to EAGAIN well before the cap and the clean-boundary behaviour is
// unchanged. Under a flood the cap is 32768 recvs of 32 bytes, which at
// the drain rate measured in round 5 (~8.56 MB/s) returns in ~0.12 s.
// Anything past the cap stays queued and is handled by the normal receive
// paths (clock values in 4-byte units, data via _processCommand), exactly
// as input arriving just after a flush is; the retained-partial resets
// below still run either way.
#define DOLPHIN_FLUSH_MAX_BYTES (1024 * 1024)

static void _flushSocket(Socket socket) {
	uint8_t buffer[32];
	size_t flushed = 0;
	while (flushed < DOLPHIN_FLUSH_MAX_BYTES) {
		size_t want = sizeof(buffer);
		if (want > DOLPHIN_FLUSH_MAX_BYTES - flushed) {
			want = DOLPHIN_FLUSH_MAX_BYTES - flushed;
		}
		ssize_t gotten = SocketRecv(socket, buffer, want);
		if (gotten <= 0) {
			break;
		}
		flushed += (size_t) gotten;
	}
}

void _flush(struct GBASIODolphin* dol) {
	// Discard everything currently available (not just full 32-byte
	// chunks), up to DOLPHIN_FLUSH_MAX_BYTES per socket, and drop any
	// retained partial bytes, so a (re)started session begins on a clean
	// boundary.
	_flushSocket(dol->clock);
	_flushSocket(dol->data);
	dol->clockGot = 0;
	dol->dataGot = 0;
}

int32_t _processCommand(struct GBASIODolphin* dol, uint32_t cyclesLate) {
	// This does not include the stop bits due to compatibility reasons
	int bitsOnLine = 8;
	uint8_t* buffer = dol->dataBuf;

	// Bytes of the command currently being received are retained in
	// dol->dataBuf (dol->dataGot of 5 at most). A command whose payload
	// arrives split across TCP segments is completed by later calls
	// instead of losing the bytes already consumed, which permanently
	// misaligned the command stream in the original code.
	if (dol->dataGot < 1) {
		int gotten = SocketRecv(dol->data, buffer, 1);
		if (gotten < 1) {
			return -1;
		}
		dol->dataGot = 1;
	}

	size_t want = 1;
	switch (buffer[0]) {
	case JOY_RESET:
	case JOY_POLL:
		bitsOnLine += 24;
		break;
	case JOY_RECV:
		want = 5;
		break;
	case JOY_TRANS:
		bitsOnLine += 40;
		break;
	}

	while (dol->dataGot < want) {
		int gotten = SocketRecv(dol->data, &buffer[dol->dataGot], want - dol->dataGot);
		if (gotten <= 0) {
			return -1;
		}
		dol->dataGot += (size_t) gotten;
	}
	dol->dataGot = 0;

	if (buffer[0] == JOY_RECV) {
		mLOG(GBA_SIO, DEBUG, "DOL recv: %02X%02X%02X%02X", buffer[1], buffer[2], buffer[3], buffer[4]);
		bitsOnLine += 40;
	}

	if (!dol->active) {
		return 0;
	}

	int sent = GBASIOJOYSendCommand(&dol->d, buffer[0], &buffer[1]);
	SocketSend(dol->data, &buffer[1], sent);

	return bitsOnLine * CYCLES_PER_BIT - cyclesLate;
}

bool GBASIODolphinIsConnected(struct GBASIODolphin* dol) {
	return dol->data != INVALID_SOCKET;
}
