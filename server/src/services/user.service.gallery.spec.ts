import { UserUpdateMeDto } from 'src/dtos/user.dto.js';
import { UserService } from 'src/services/user.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { newTestService } from 'test/utils.js';

describe(UserService.name, () => {
  describe('updateMe', () => {
    it('should still change the password for a Gallery app that sends it here', async () => {
      const { sut, mocks } = newTestService(UserService);
      const auth = AuthFactory.create();
      const dto = UserUpdateMeDto.schema.parse({ password: 'new-password' });
      mocks.crypto.hashBcrypt.mockResolvedValue('hashed');
      mocks.user.update.mockResolvedValue(UserFactory.create() as never);

      await sut.updateMe(auth, dto);

      expect(mocks.crypto.hashBcrypt).toHaveBeenCalledWith('new-password', 10);
      expect(mocks.user.update).toHaveBeenCalledWith(
        auth.user.id,
        expect.objectContaining({ password: 'hashed', shouldChangePassword: false }),
      );
    });

    it('should leave the password alone when none is sent', async () => {
      const { sut, mocks } = newTestService(UserService);
      mocks.user.update.mockResolvedValue(UserFactory.create() as never);

      await sut.updateMe(AuthFactory.create(), UserUpdateMeDto.schema.parse({ name: 'Name' }));

      expect(mocks.crypto.hashBcrypt).not.toHaveBeenCalled();
      expect(mocks.user.update.mock.calls[0][1]).not.toHaveProperty('password');
    });
  });
});
