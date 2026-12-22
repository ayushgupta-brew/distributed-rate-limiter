# ---- build stage ----
FROM node:20-alpine AS build
WORKDIR /app

COPY package*.json ./
RUN npm ci

COPY . .

# Vite inlines import.meta.env.* at BUILD time — this is why it's a build ARG, not runtime env.
ARG VITE_ADMIN_KEY=change-me
ENV VITE_ADMIN_KEY=$VITE_ADMIN_KEY

RUN npm run build

# ---- serve stage ----
FROM nginx:alpine
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.dashboard.conf /etc/nginx/conf.d/default.conf
EXPOSE 80