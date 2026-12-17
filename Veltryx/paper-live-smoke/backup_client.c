/*
 * Offline-mode headless clients for /backup access checks on a disposable
 * Paper 26.3 server. Never connect this probe to a production server.
 * Compile against the pinned mcprotocol.c api.c/api.h; see README.md.
 */
#include "api.h"
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

struct peer {
    McClient *client;
    bool denied, started, created, failed;
};

static bool contains(const unsigned char *bytes, size_t length, const char *text) {
    size_t size = strlen(text);
    for (size_t i = 0; i + size <= length; i++) {
        if (memcmp(bytes + i, text, size) == 0) return true;
    }
    return false;
}

static void received(void *userdata, McState state, int32_t id,
                     const unsigned char *payload, size_t length) {
    (void) id;
    if (state != MC_STATE_PLAY) return;
    struct peer *peer = userdata;
    if (contains(payload, length, "You don't have permission")) peer->denied = true;
    if (contains(payload, length, "Backup started")) peer->started = true;
    if (contains(payload, length, "Created ")) peer->created = true;
    if (contains(payload, length, "Backup failed") || contains(payload, length, "Backup stopped:")) peer->failed = true;
}

static bool poll_packets(struct peer *peer) {
    char error[256] = "";
    if (mc_client_poll(peer->client, 50, error, sizeof(error)) < 0) {
        fprintf(stderr, "Client poll failed: %s\n", error);
        return false;
    }
    return true;
}

int main(int argc, char **argv) {
    if (argc != 4 || (strcmp(argv[3], "op") != 0 && strcmp(argv[3], "nonop") != 0)) {
        fprintf(stderr, "Usage: backup_client <port> <offline-name> <op|nonop>\n");
        return 2;
    }
    char *end = NULL;
    long port = strtol(argv[1], &end, 10);
    if (!end || *end || port < 1 || port > 65535) return 2;
    bool op = strcmp(argv[3], "op") == 0;
    struct peer peer = {0};
    char error[256] = "";
    McCallbacks callbacks = { .on_packet = received };
    peer.client = mc_client_create(777, &callbacks, &peer, error, sizeof(error));
    if (!peer.client || mc_client_connect(peer.client, "127.0.0.1", (uint16_t) port,
                                          argv[2], error, sizeof(error)) != 0) {
        fprintf(stderr, "Client connection failed: %s\n", error);
        if (peer.client) mc_client_destroy(peer.client);
        return 1;
    }
    printf("CONNECTED %s\n", argv[2]); fflush(stdout);

    /* Drain initial world packets before sending the command. */
    time_t ready = time(NULL) + 8;
    bool ok = true;
    while (time(NULL) < ready && ok) ok = poll_packets(&peer);
    if (ok && mc_client_send_command(peer.client, "/veltryx:backup", error, sizeof(error)) != 0) {
        fprintf(stderr, "Could not send backup command: %s\n", error);
        ok = false;
    }
    time_t deadline = time(NULL) + 120;
    while (ok && time(NULL) < deadline && !peer.failed
            && !(op ? peer.started && peer.created : peer.denied)) ok = poll_packets(&peer);
    ok = ok && (op ? peer.started && peer.created && !peer.denied && !peer.failed
                   : peer.denied && !peer.started);
    printf("%s denied=%d started=%d created=%d failed=%d\n", ok ? "BACKUP_CLIENT_PASS" : "BACKUP_CLIENT_FAIL",
           peer.denied, peer.started, peer.created, peer.failed);
    mc_client_destroy(peer.client);
    return ok ? 0 : 1;
}
