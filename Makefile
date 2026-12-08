SERVER_DIR := dev-server
PLUGINS_DIR := $(SERVER_DIR)/plugins
PAPER_JAR := $(SERVER_DIR)/paper.jar
VERSION := $(shell sed -n 's/^version = "\(.*\)"/\1/p' build.gradle.kts)
BUILT_JAR := build/libs/MkBridge-$(VERSION).jar
DEV_OP_JAR := build/libs/DevAutoOp.jar
SERVER_PLUGIN := $(PLUGINS_DIR)/MkBridge-$(VERSION).jar
SERVER_DEV_OP := $(PLUGINS_DIR)/DevAutoOp.jar
SERVER_PID := $(SERVER_DIR)/server.pid

.PHONY: build server stop clean

build: $(BUILT_JAR)
	@if [ -f $(SERVER_PID) ]; then $(MAKE) --no-print-directory $(SERVER_PID); fi

$(BUILT_JAR): $(shell find src/main src/test -type f) build.gradle.kts settings.gradle.kts
	./gradlew build

$(DEV_OP_JAR): $(shell find src/dev -type f) build.gradle.kts settings.gradle.kts
	./gradlew devJar

$(SERVER_DIR) $(PLUGINS_DIR):
	mkdir -p $@

$(SERVER_DIR)/eula.txt: | $(SERVER_DIR)
	echo "eula=true" > $@

$(PAPER_JAR): | $(SERVER_DIR)
	curl -fL -o $@ "$$(curl -fsSL https://fill.papermc.io/v3/projects/paper/versions/26.3/builds/latest | jq -r '.downloads."server:default".url')"

$(SERVER_PLUGIN): $(BUILT_JAR) | $(PLUGINS_DIR)
	rm -f $(PLUGINS_DIR)/MkBridge-*.jar
	cp $< $@

$(SERVER_DEV_OP): $(DEV_OP_JAR) | $(PLUGINS_DIR)
	cp $< $@

$(SERVER_PID): $(SERVER_PLUGIN) $(SERVER_DEV_OP) | $(SERVER_DIR)/eula.txt $(PAPER_JAR)
	@$(MAKE) --no-print-directory stop
	printf "online-mode=false\nwhite-list=false\nenforce-whitelist=false\nop-permission-level=4\n" > $(SERVER_DIR)/server.properties
	cd $(SERVER_DIR) && { java -Xms1G -Xmx2G -jar paper.jar --nogui > server.log 2>&1 & echo $$! > server.pid; }

server: $(SERVER_PID)

stop:
	@if [ -f $(SERVER_PID) ]; then \
		pid=$$(cat $(SERVER_PID)); \
		kill $$pid 2>/dev/null || true; \
		while kill -0 $$pid 2>/dev/null; do sleep 0.5; done; \
		rm -f $(SERVER_PID); \
	fi

clean:
	./gradlew clean
