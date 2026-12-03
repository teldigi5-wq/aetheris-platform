FROM node:22.23.4-alpine3.24@sha256:ebc216c22db53dbde85719a874978d5aec04e6e405ad26a3804c6f9abc4ca1a9 AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:1.31.8-alpine3.24@sha256:713fc2ebfd92e8217db451477182ee91944b123d2b1ee9fd5a8c6e91ca6c3a11
# Alpine v3.24 CVE-2026-4738: pin the fixed zlib package (1.4-r0).
# Apply every published security update of the pinned Alpine v3.24 release at build
# time. Exact revision pins broke the build whenever Alpine moved on (OpenSSL
# 3.5.9-r1 superseded by 3.5.10-r0; BusyBox CVE-2026-140044 HIGH fixed in
# 1.37.0-r32 on 2026-12-03). The exact-image Trivy gate in build.yml still blocks
# any HIGH/CRITICAL finding left in the final image.
RUN apk upgrade --no-cache \
 && apk add --no-cache 'zlib=1.4-r0' \
 && for pkg in nginx-module-xslt nginx-module-njs nginx-module-image-filter nginx-module-geoip \
               libxslt libxml2; do \
      if apk info -e "$pkg" >/dev/null 2>&1; then apk del --no-cache "$pkg"; fi; \
    done \
 && ! apk info -e libxml2 >/dev/null 2>&1 \
 && ! apk info -e libxslt >/dev/null 2>&1 \
 && nginx -t
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
