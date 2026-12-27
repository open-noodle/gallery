---
sidebar_position: 40
---

# Kubernetes

Gallery has no Helm chart of its own. It runs with [Immich's chart](https://github.com/immich-app/immich-charts) when you
replace the two image names, because Gallery is a drop-in replacement for Immich's server and machine learning images.

:::caution
We check that the chart renders with these values, but we do not test it on a cluster.
:::

```yaml title="values.yaml"
controllers:
  main:
    containers:
      main:
        image:
          tag: v6.0.1 # the Gallery version, not an Immich version
        env:
          # your database, see the chart's README
          DB_HOSTNAME: gallery-postgres
          DB_USERNAME: gallery
          DB_DATABASE_NAME: gallery
          DB_PASSWORD: change-me

immich:
  persistence:
    library:
      existingClaim: gallery-library # a volume claim you create first

valkey:
  enabled: true

server:
  controllers:
    main:
      containers:
        main:
          image:
            repository: ghcr.io/open-noodle/gallery-server

machine-learning:
  controllers:
    main:
      containers:
        main:
          image:
            repository: ghcr.io/open-noodle/gallery-ml
```

The chart does not install a database. You need PostgreSQL with the VectorChord extension, 0.4 or newer; the
[chart's README](https://github.com/immich-app/immich-charts#configuration) shows how to set one up.

```bash
helm install --create-namespace --namespace gallery gallery oci://ghcr.io/immich-app/immich-charts/immich -f values.yaml
```

:::caution DNS in Alpine containers
Gallery makes use of Alpine container images. These can encounter [a DNS resolution bug](https://stackoverflow.com/a/65593511) on Kubernetes clusters if the host
nodes have a search domain set, like:

```
$ cat /etc/resolv.conf
search home.lan
nameserver 192.168.1.1
```

:::
