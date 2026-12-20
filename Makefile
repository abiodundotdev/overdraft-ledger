.PHONY: build test up down

build:
	./gradlew build -x test

test:
	./gradlew test

up:
	docker compose up --build -d

down:
	docker compose down -v
