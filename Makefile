CC ?= cc
CFLAGS ?= -O2 -Wall -Wextra
JAVAC ?= javac
JAVA ?= java

.PHONY: all run
all: build/cache_trace build/classes/CacheSimulator.class

build/cache_trace: cache_trace.c
	mkdir -p build
	$(CC) $(CPPFLAGS) $(CFLAGS) -std=c11 $< $(LDFLAGS) -o $@

build/classes/CacheSimulator.class: CacheSimulator.java CacheTrace.java
	mkdir -p build/classes
	$(JAVAC) --release 17 -encoding UTF-8 -d build/classes $^

run: all
	$(JAVA) -cp build/classes CacheSimulator
