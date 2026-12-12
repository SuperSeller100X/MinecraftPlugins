/*
 * Two offline, headless protocol-777 clients for GameplayProbe.
 * Compile against mcprotocol.c's api.c/api.h; see README.md. Only connect this
 * to the opt-in disposable test server. It is not a graphical Minecraft client.
 */
#include "api.h"
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

struct peer {
    const char *name;
    McClient *client;
    bool gated, agree, target, self, reconnect, done, confirmed;
};

static bool contains(const unsigned char *bytes, size_t length, const char *text) {
    size_t size = strlen(text);
    if (size > length) return false;
    for (size_t i = 0; i + size <= length; i++)
        if (memcmp(bytes + i, text, size) == 0) return true;
    return false;
}

static void received(void *userdata, McState state, int32_t id,
                     const unsigned char *payload, size_t length) {
    (void) id;
    if (state != MC_STATE_PLAY) return;
    struct peer *peer = userdata;
    if (contains(payload, length, "VX_GATED_NOW")) peer->gated = true;
    if (contains(payload, length, "VX_AGREE_NOW")) peer->agree = true;
    if (contains(payload, length, "VX_TARGET_NOW")) peer->target = true;
    if (contains(payload, length, "VX_SELF_NOW")) peer->self = true;
    if (contains(payload, length, "VX_RECONNECT_NOW")) peer->reconnect = true;
    if (contains(payload, length, "VX_DONE")) peer->done = true;
    if (contains(payload, length, "VX_CONFIRMED")) peer->confirmed = true;
}

static bool connect_peer(struct peer *peer, uint16_t port) {
    char error[256] = "";
    McCallbacks callbacks = {.on_packet = received};
    peer->client = mc_client_create(777, &callbacks, peer, error, sizeof(error));
    if (!peer->client || mc_client_connect(peer->client, "127.0.0.1", port, peer->name,
                                          error, sizeof(error)) != 0) {
        fprintf(stderr, "%s: connection failed: %s\n", peer->name, error);
        if (peer->client) mc_client_destroy(peer->client);
        peer->client = NULL;
        return false;
    }
    printf("CONNECTED %s\n", peer->name); fflush(stdout);
    return true;
}

/* Drain bursts fairly: alternating a single packet per peer can starve a
 * reconnecting client behind hundreds of chunks and miss keepalives. */
static bool pump(struct peer *peer) {
    if (!peer->client) return true;
    for (int i = 0; i < 128; i++) {
        char error[256] = "";
        int result = mc_client_poll(peer->client, 30, error, sizeof(error));
        if (result < 0) {
            fprintf(stderr, "%s poll failed: %s\n", peer->name, error);
            return false;
        }
        if (result == 0) break;
    }
    return true;
}

static bool command(struct peer *peer, const char *text) {
    char error[256] = "";
    printf("COMMAND %s %s\n", peer->name, text); fflush(stdout);
    if (mc_client_send_command(peer->client, text, error, sizeof(error)) != 0) {
        fprintf(stderr, "%s: command failed: %s\n", peer->name, error);
        return false;
    }
    return true;
}

int main(int argc, char **argv) {
    int port = argc == 2 ? atoi(argv[1]) : 25590;
    if (port < 1 || port > 65535) return 2;
    struct peer alice = {.name = "vxAlice"}, bob = {.name = "vxBob"};
    if (!connect_peer(&alice, (uint16_t) port)) return 1;
    if (!connect_peer(&bob, (uint16_t) port)) { mc_client_destroy(alice.client); return 1; }
    time_t deadline = time(NULL) + 140, reconnect_at = 0;
    bool ok = true, acknowledged = false;
    while (time(NULL) < deadline && !bob.confirmed) {
        if (!pump(&alice) || !pump(&bob)) { ok = false; break; }
        if (alice.gated) { alice.gated = false; if (!command(&alice, "/kill")) { ok = false; break; } }
        if (alice.agree) { alice.agree = false; if (!command(&alice, "/rules agree")) { ok = false; break; } }
        if (bob.agree) { bob.agree = false; if (!command(&bob, "/rules agree")) { ok = false; break; } }
        if (alice.target) { alice.target = false; if (!command(&alice, "/kill vxBob")) { ok = false; break; } }
        if (alice.self) { alice.self = false; if (!command(&alice, "/kill")) { ok = false; break; } }
        if (bob.done && !acknowledged) {
            acknowledged = true;
            if (!command(&bob, "/rules vxprobe-done")) { ok = false; break; }
        }
        if (bob.reconnect && bob.client) {
            bob.reconnect = false; mc_client_destroy(bob.client); bob.client = NULL;
            reconnect_at = time(NULL) + 2;
            printf("DISCONNECTED vxBob for reconnect\n"); fflush(stdout);
        }
        if (!bob.client && reconnect_at && time(NULL) >= reconnect_at) {
            reconnect_at = 0;
            if (!connect_peer(&bob, (uint16_t) port)) { ok = false; break; }
        }
    }
    if (!bob.confirmed) { fprintf(stderr, "Gameplay probe did not finish successfully\n"); ok = false; }
    if (alice.client) mc_client_destroy(alice.client);
    if (bob.client) mc_client_destroy(bob.client);
    if (ok) printf("HEADLESS_CLIENT_PASS\n");
    return ok ? 0 : 1;
}
