FROM ghcr.io/immich-app/base-server-dev:202612011108@sha256:9035fda1d757dd24b2d98dd23e9d36e4b83989439708e87b2dd8dd81cb50bbc6
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0 \
  CI=1 \
  COREPACK_HOME=/tmp

RUN npm install --global corepack@latest && \
  corepack enable pnpm

WORKDIR /usr/src/app

COPY package* pnpm* .pnpmfile.cjs ./
# Gallery isolates e2e-auth-server as its own pnpm workspace (packages/e2e-auth-server/pnpm-workspace.yaml)
# so its OIDC deps stay out of the monorepo root lockfile. That workspace marker must land alongside the
# manifest BEFORE install, or pnpm walks up to the monorepo root and resolves against the wrong lockfile.
# And with no committed lockfile here, install must NOT be --frozen-lockfile.
COPY ./packages/e2e-auth-server/package.json ./packages/e2e-auth-server/pnpm-workspace.yaml ./packages/e2e-auth-server/

WORKDIR /usr/src/app/packages/e2e-auth-server
RUN pnpm install

COPY ./packages/e2e-auth-server ./

EXPOSE 2286
CMD ["pnpm", "run", "start"]
