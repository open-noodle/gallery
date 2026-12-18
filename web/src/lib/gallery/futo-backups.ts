// Gallery does not offer FUTO Backups, the paid FUTO service upstream unhid in v4.0.0 (immich-33864, immich-33978).
// Upstream's server module stays and does nothing until someone configures it; the web hides every entry point:
// the admin nav button, the sidebar reminder, the /admin/backups pages (they redirect to Maintenance, where the
// database backups are), and the FUTO choice when restoring in maintenance mode.
export const galleryShowsFutoBackups = false;
