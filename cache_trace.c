#include <ctype.h>
#include <inttypes.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { SET_COUNT = 1024, BLOCK_SIZE = 64, WAYS = 4 };
typedef enum { LRU, FIFO, RANDOM, EVICTED_COUNT } Policy;

typedef struct {
    uint64_t block;
    uint64_t loaded_at;
    uint64_t last_access;
    bool valid;
} Way;

typedef struct {
    uint64_t block;
    uint64_t accesses;
    uint64_t evictions;
    uint64_t last_access;
    uint64_t last_eviction;
} History;

typedef struct {
    History *entries;
    size_t capacity;
    size_t size;
} HistoryTable;

static Way cache[SET_COUNT][WAYS];

static bool parse_number(const char *token, uint64_t *number)
{
    int base = 10;
    if (token[0] == '0' && (token[1] == 'x' || token[1] == 'X')) {
        token += 2;
        base = 16;
    }
    if (!*token)
        return false;

    uint64_t value = 0;
    for (; *token; token++) {
        int ch = tolower((unsigned char)*token);
        int digit = ch >= '0' && ch <= '9' ? ch - '0' : ch - 'a' + 10;
        if (!(ch >= '0' && ch <= '9') && !(ch >= 'a' && ch <= 'f'))
            return false;
        if (digit >= base || value > (UINT64_MAX - (unsigned)digit) / (unsigned)base)
            return false;
        value = value * (unsigned)base + (unsigned)digit;
    }
    *number = value;
    return true;
}

/* A slot with zero accesses is unused, including when the block number is zero. */
static History *history_slot(HistoryTable *table, uint64_t block)
{
    uint64_t hash = (block ^ (block >> 23)) * UINT64_C(0x9E3779B97F4A7C15);
    hash ^= hash >> 32;
    size_t mask = table->capacity - 1;
    size_t index = (size_t)hash & mask;
    while (table->entries[index].accesses && table->entries[index].block != block)
        index = (index + 1) & mask;
    return &table->entries[index];
}

static void record_access(HistoryTable *table, uint64_t block, uint64_t tick)
{
    if (table->size >= table->capacity / 2) {
        size_t capacity = table->capacity ? table->capacity * 2 : 64;
        HistoryTable next = {calloc(capacity, sizeof(History)), capacity, table->size};
        if (!next.entries) {
            fputs("Could not allocate block history.\n", stderr);
            exit(EXIT_FAILURE);
        }
        for (size_t i = 0; i < table->capacity; i++) {
            History *entry = &table->entries[i];
            if (entry->accesses)
                *history_slot(&next, entry->block) = *entry;
        }
        free(table->entries);
        *table = next;
    }

    History *entry = history_slot(table, block);
    if (!entry->accesses) {
        entry->block = block;
        table->size++;
    }
    entry->accesses++;
    entry->last_access = tick;
}

static double eviction_score(const History *entry, uint64_t tick)
{
    return (double)entry->accesses
        + 2.0 * (double)entry->evictions / (1.0 + 0.05 * (double)(tick - entry->last_eviction));
}

static int replacement_way(const Way *ways, Policy policy, HistoryTable *history,
                           uint64_t tick, uint32_t *random_state)
{
    if (policy == RANDOM) {
        /* Use a fixed 32-bit generator so a seed produces the same trace on each OS. */
        *random_state = *random_state * UINT32_C(1664525) + UINT32_C(1013904223);
        return (int)(*random_state >> 30);
    }

    int victim = 0;
    if (policy == EVICTED_COUNT) {
        const History *oldest = history_slot(history, ways[0].block);
        double best = eviction_score(oldest, tick);
        for (int i = 1; i < WAYS; i++) {
            const History *candidate = history_slot(history, ways[i].block);
            double score = eviction_score(candidate, tick);
            if (score < best || (score == best && candidate->last_access < oldest->last_access)) {
                victim = i;
                oldest = candidate;
                best = score;
            }
        }
        return victim;
    }

    for (int i = 1; i < WAYS; i++) {
        if (policy == FIFO ? ways[i].loaded_at < ways[victim].loaded_at
                           : ways[i].last_access < ways[victim].last_access)
            victim = i;
    }
    return victim;
}

static void print_address(uint64_t address)
{
    printf("0x%05" PRIX64, address);
}

static void print_trace(uint64_t step, uint64_t address, unsigned set, bool hit,
                        const Way *ways, bool evicted, uint64_t victim, uint64_t misses)
{
    printf("%" PRIu64 ",", step);
    print_address(address);
    printf(",%u,%s", set, hit ? "HIT" : "MISS");
    for (int i = 0; i < WAYS; i++) {
        putchar(',');
        if (ways[i].valid)
            print_address(ways[i].block * BLOCK_SIZE);
    }
    putchar(',');
    if (evicted)
        print_address(victim * BLOCK_SIZE);
    printf(",%" PRIu64 "\n", misses);
}

static int read_token(char *token, size_t capacity)
{
    int ch;
    do {
        ch = getchar();
    } while (ch != EOF && (isspace(ch) || ch == ','));
    if (ch == EOF)
        return 0;

    size_t length = 0;
    do {
        if (length + 1 == capacity || ch == '\0')
            return -1;
        token[length++] = (char)ch;
        ch = getchar();
    } while (ch != EOF && !isspace(ch) && ch != ',');
    token[length] = '\0';
    return 1;
}

int main(int argc, char **argv)
{
    const char *names[] = {"lru", "fifo", "random", "evicted-count"};
    uint64_t seed;
    int choice = -1;
    if (argc >= 2) {
        for (int i = 0; i < (int)(sizeof(names) / sizeof(names[0])); i++) {
            if (strcmp(argv[1], names[i]) == 0)
                choice = i;
        }
    }
    bool summary = argc == 4 && strcmp(argv[3], "--summary") == 0;
    if ((argc != 3 && !summary) || choice < 0 || !parse_number(argv[2], &seed) || seed > UINT32_MAX) {
        fputs("Usage: cache_trace {lru|fifo|random|evicted-count} SEED [--summary]\n"
              "Read decimal or 0x-prefixed 64-bit addresses from stdin.\n", stderr);
        return EXIT_FAILURE;
    }

    Policy policy = (Policy)choice;
    uint32_t random_state = (uint32_t)seed;
    HistoryTable history = {0};
    uint64_t step = 0;
    uint64_t misses = 0;
    if (!summary)
        puts("step,address,set,result,way0,way1,way2,way3,evicted,cumulative_misses");

    char token[80];
    int token_status;
    while ((token_status = read_token(token, sizeof(token))) > 0) {
        uint64_t address;
        if (!parse_number(token, &address)) {
            fprintf(stderr, "Invalid address at access %" PRIu64 ": %s\n", step + 1, token);
            free(history.entries);
            return EXIT_FAILURE;
        }

        step++;
        uint64_t block = address / BLOCK_SIZE;
        unsigned set = (unsigned)(block % SET_COUNT);
        Way *ways = cache[set];
        int hit_way = -1;
        int empty_way = -1;
        for (int i = 0; i < WAYS; i++) {
            if (ways[i].valid && ways[i].block == block) {
                hit_way = i;
                break;
            }
            if (!ways[i].valid && empty_way < 0)
                empty_way = i;
        }

        bool hit = hit_way >= 0;
        bool evicted = false;
        uint64_t victim = 0;
        if (hit) {
            ways[hit_way].last_access = step;
        } else {
            misses++;
            int target = empty_way;
            if (target < 0) {
                target = replacement_way(ways, policy, &history, step, &random_state);
                evicted = true;
                victim = ways[target].block;
                if (policy == EVICTED_COUNT) {
                    History *entry = history_slot(&history, victim);
                    entry->evictions++;
                    entry->last_eviction = step;
                }
            }
            ways[target] = (Way){block, step, step, true};
        }
        if (policy == EVICTED_COUNT)
            record_access(&history, block, step);
        if (!summary)
            print_trace(step, address, set, hit, ways, evicted, victim, misses);
    }

    free(history.entries);
    if (token_status < 0 || ferror(stdin) || step == 0) {
        fputs("Expected a non-empty address trace with valid tokens.\n", stderr);
        return EXIT_FAILURE;
    }
    if (summary)
        printf("hits,misses\n%" PRIu64 ",%" PRIu64 "\n", step - misses, misses);
    return fflush(stdout) == 0 ? EXIT_SUCCESS : EXIT_FAILURE;
}
