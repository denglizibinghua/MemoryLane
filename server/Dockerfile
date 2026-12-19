# ── Stage 1: Build ──
FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /build
COPY pom.xml .
COPY src/ src/
RUN mvn package -DskipTests -B -q

# ── Stage 2: Runtime ──
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Tesseract OCR fallback — install native engine + language packs from Alpine so
# JNA can load libtesseract/liblept inside the container.
RUN apk add --no-cache tesseract-ocr tesseract-ocr-data-chi_sim tesseract-ocr-data-eng && \
    mkdir -p /app/tessdata/tessdata && \
    cp /usr/share/tessdata/chi_sim.traineddata \
       /usr/share/tessdata/eng.traineddata \
       /app/tessdata/tessdata/

COPY --from=build /build/target/*.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
