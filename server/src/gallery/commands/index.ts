import { PrivatePhotosCommand } from 'src/gallery/commands/private-photos.command.js';
import { switchToImmichProviders } from 'src/gallery/commands/switch-to-immich.command.js';

export const galleryCommands = [...switchToImmichProviders, PrivatePhotosCommand];
