import { SALT_ROUNDS } from 'src/constants.js';
import { UserUpdateMeDto } from 'src/dtos/user.dto.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';

/** The columns a `PUT /users/me` with a password writes; see GalleryUserUpdateMeExtension. */
export const getPasswordUpdate = async (cryptoRepository: CryptoRepository, { password }: UserUpdateMeDto) =>
  password ? { password: await cryptoRepository.hashBcrypt(password, SALT_ROUNDS), shouldChangePassword: false } : {};
