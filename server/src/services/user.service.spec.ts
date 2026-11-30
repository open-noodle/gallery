import { BadRequestException, InternalServerErrorException, NotFoundException } from '@nestjs/common';
import { Readable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { UserAdmin } from 'src/database.js';
import { CacheControl, JobName, JobStatus, UserMetadataKey } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { getRelativeProfileImagePath } from 'src/gallery/utils/storage-keys.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { Resource } from 'src/resource-paths.js';
import { UserService } from 'src/services/user.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { ImmichFileResponse } from 'src/utils/file.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { systemConfigStub } from 'test/fixtures/system-config.stub.js';
import { userStub } from 'test/fixtures/user.stub.js';
import { factory, newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

vi.mock('node:fs', async (importOriginal) => {
  const original = await importOriginal<typeof import('node:fs')>();
  return {
    ...original,
    createReadStream: vi.fn().mockReturnValue(Readable.from(Buffer.from('fake-image-data'))),
  };
});

const makeDeletedAt = (daysAgo: number) => {
  const deletedAt = new Date();
  deletedAt.setDate(deletedAt.getDate() - daysAgo);
  return deletedAt;
};

describe(UserService.name, () => {
  let sut: UserService;
  let mocks: ServiceMocks;

  beforeAll(() => {
    (storageBackends as any).diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(UserService));
    mocks.user.get.mockImplementation((userId) =>
      Promise.resolve([userStub.admin, userStub.user1].find((user) => user.id === userId) ?? undefined),
    );
    // GREEN: handleUserDelete enumerates owned albums before deleteAll; default to empty so
    // existing tests that don't mock getAllIds don't get a non-iterable undefined.
    mocks.album.getAllIds.mockResolvedValue([]);
  });

  describe('getAll', () => {
    it('admin should get all users', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);

      mocks.user.getList.mockResolvedValue([user]);

      await expect(sut.search(auth)).resolves.toEqual([expect.objectContaining({ id: user.id, email: user.email })]);

      expect(mocks.user.getList).toHaveBeenCalledWith({ withDeleted: false });
    });

    it('non-admin should get all users when publicUsers enabled', async () => {
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);

      mocks.user.getList.mockResolvedValue([user]);

      await expect(sut.search(auth)).resolves.toEqual([expect.objectContaining({ id: user.id, email: user.email })]);

      expect(mocks.user.getList).toHaveBeenCalledWith({ withDeleted: false });
    });

    it('non-admin user should only receive itself when publicUsers is disabled', async () => {
      mocks.user.getList.mockResolvedValue([userStub.user1]);
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.publicUsersDisabled);

      await expect(sut.search(authStub.user1)).resolves.toEqual([
        expect.objectContaining({
          id: authStub.user1.user.id,
          email: authStub.user1.user.email,
        }),
      ]);

      expect(mocks.user.getList).not.toHaveBeenCalledWith({ withDeleted: false });
    });

    it('should return empty list when publicUsers is disabled and user not found', async () => {
      const unknownId = newUuid();
      const auth = factory.auth({ user: { id: unknownId, isAdmin: false } });
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.publicUsersDisabled);
      mocks.user.get.mockResolvedValue(void 0);

      await expect(sut.search(auth)).resolves.toEqual([]);
    });

    it('admin should get all users even when publicUsers is disabled', async () => {
      const adminUser = factory.userAdmin({ isAdmin: true });
      const auth = factory.auth({ user: adminUser });
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.publicUsersDisabled);
      mocks.user.getList.mockResolvedValue([adminUser]);

      await expect(sut.search(auth)).resolves.toEqual([
        expect.objectContaining({ id: adminUser.id, email: adminUser.email }),
      ]);

      expect(mocks.user.getList).toHaveBeenCalledWith({ withDeleted: false });
    });

    // Regression guard: userService.search must read config from cache, not rebuild
    // it per request. The uncached path runs class-transformer + class-validator over
    // the full nested SystemConfigDto and adds ~1-3s per call on slower CPUs.
    it('should read system config from cache across requests', async () => {
      clearConfigCache();
      const user = UserFactory.create();
      const auth = AuthFactory.create(user);
      mocks.user.getList.mockResolvedValue([user]);

      await sut.search(auth);
      await sut.search(auth);
      await sut.search(auth);

      expect(mocks.systemMetadata.get).toHaveBeenCalledTimes(1);
    });
  });

  describe('get', () => {
    it('should get a user by id', async () => {
      mocks.user.get.mockResolvedValue(userStub.admin);

      await sut.get(authStub.admin.user.id);

      expect(mocks.user.get).toHaveBeenCalledWith(authStub.admin.user.id, { withDeleted: false });
    });

    it('should throw an error if a user is not found', async () => {
      mocks.user.get.mockResolvedValue(void 0);

      await expect(sut.get(authStub.admin.user.id)).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.user.get).toHaveBeenCalledWith(authStub.admin.user.id, { withDeleted: false });
    });
  });

  describe('getMe', () => {
    it("should get the auth user's info", async () => {
      const user = authStub.admin.user;

      await expect(sut.getMe(authStub.admin)).resolves.toMatchObject({
        id: user.id,
        email: user.email,
      });
    });

    it('should throw BadRequestException if user is not found', async () => {
      const unknownId = newUuid();
      const auth = factory.auth({ user: { id: unknownId } });
      mocks.user.get.mockResolvedValue(void 0);

      await expect(sut.getMe(auth)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.user.get).toHaveBeenCalledWith(unknownId, {});
    });
  });

  describe('updateMe', () => {
    it('should update user name', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });
      const updatedUser = { ...user, name: 'New Name' };
      mocks.user.update.mockResolvedValue(updatedUser);

      const result = await sut.updateMe(auth, { name: 'New Name' });

      expect(result).toMatchObject({ name: 'New Name' });
      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        email: undefined,
        name: 'New Name',
        avatarColor: undefined,
      });
    });

    it('should update email when not a duplicate', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });
      const updatedUser = { ...user, email: 'new@test.com' };
      mocks.user.getByEmail.mockResolvedValue(void 0);
      mocks.user.update.mockResolvedValue(updatedUser);

      const result = await sut.updateMe(auth, { email: 'new@test.com' });

      expect(result).toMatchObject({ email: 'new@test.com' });
      expect(mocks.user.getByEmail).toHaveBeenCalledWith('new@test.com');
    });

    it('should allow updating to own email', async () => {
      const user = factory.userAdmin({ email: 'existing@test.com' });
      const auth = factory.auth({ user });
      mocks.user.getByEmail.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(user);

      await expect(sut.updateMe(auth, { email: 'existing@test.com' })).resolves.toBeDefined();
    });

    it('should throw error when email is already in use by another account', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });
      const otherUser = factory.userAdmin({ email: 'other@test.com' });
      mocks.user.getByEmail.mockResolvedValue(otherUser);

      await expect(sut.updateMe(auth, { email: 'other@test.com' })).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.user.update).not.toHaveBeenCalled();
    });

    it('should update avatarColor', async () => {
      const user = factory.userAdmin();
      const auth = factory.auth({ user });
      mocks.user.update.mockResolvedValue(user);

      await sut.updateMe(auth, { avatarColor: 'primary' as any });

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, expect.objectContaining({ avatarColor: 'primary' }));
    });
  });

  describe('getMyPreferences', () => {
    it('should get user preferences', async () => {
      mocks.user.getMetadata.mockResolvedValue([]);

      const result = await sut.getMyPreferences(authStub.user1);

      expect(result).toBeDefined();
      expect(mocks.user.getMetadata).toHaveBeenCalledWith(authStub.user1.user.id);
    });
  });

  describe('updateMyPreferences', () => {
    it('should update user preferences', async () => {
      mocks.user.getMetadata.mockResolvedValue([]);

      const result = await sut.updateMyPreferences(authStub.user1, { memories: { enabled: false } });

      expect(result).toBeDefined();
      expect(mocks.user.getMetadata).toHaveBeenCalledWith(authStub.user1.user.id);
      expect(mocks.user.upsertMetadata).toHaveBeenCalledWith(authStub.user1.user.id, {
        key: UserMetadataKey.Preferences,
        value: expect.any(Object),
      });
    });
  });

  describe('updateMe', () => {
    it('should tell the user about the changed profile', async () => {
      const user = UserFactory.create();
      mocks.user.update.mockResolvedValue(user);

      await sut.updateMe(AuthFactory.create(user), { name: 'New name' });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser(), Resource.user(user)] });
    });

    it('should not change the email to one already in use', async () => {
      const user = UserFactory.create();
      mocks.user.getByEmail.mockResolvedValue(UserFactory.create());

      await expect(sut.updateMe(AuthFactory.create(user), { email: 'taken@immich.cloud' })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('updateMyPreferences', () => {
    it('should tell the user about the changed preferences', async () => {
      const user = UserFactory.create();
      mocks.user.getMetadata.mockResolvedValue([]);
      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.updateMyPreferences(AuthFactory.create(user), { memories: { enabled: false } });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myPreferences()] });
    });
  });

  describe('createProfileImage', () => {
    it('should throw an error if the user does not exist', async () => {
      const file = { path: '/profile/path' } as Express.Multer.File;

      mocks.user.get.mockResolvedValue(void 0);
      mocks.user.update.mockResolvedValue({ ...userStub.admin, profileImagePath: file.path });

      await expect(sut.createProfileImage(authStub.admin, file)).rejects.toThrowError(BadRequestException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should throw an error if the user profile could not be updated with the new image', async () => {
      const file = { path: '/profile/path' } as Express.Multer.File;
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });
      mocks.user.get.mockResolvedValue(user);
      mocks.user.update.mockRejectedValue(new InternalServerErrorException('mocked error'));

      await expect(sut.createProfileImage(authStub.admin, file)).rejects.toThrowError(InternalServerErrorException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should throw BadRequestException and clean up raw upload when thumbnail processing fails', async () => {
      const file = { path: '/profile/path' } as Express.Multer.File;
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });

      mocks.user.get.mockResolvedValue(user);
      mocks.media.generateThumbnail.mockRejectedValue(new Error('not an image'));

      await expect(sut.createProfileImage(authStub.admin, file)).rejects.toThrowError(BadRequestException);

      expect(mocks.user.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
      expect(mocks.job.queue.mock.calls).toEqual([[{ name: JobName.FileDelete, data: { files: [file.path] } }]]);
    });

    it('should delete the raw upload and the previous profile image', async () => {
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });
      const file = { path: '/profile/path' } as Express.Multer.File;

      mocks.user.get.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...userStub.admin, profileImagePath: file.path });

      await sut.createProfileImage(authStub.admin, file);

      expect(mocks.job.queue.mock.calls).toEqual([
        [{ name: JobName.FileDelete, data: { files: [file.path, user.profileImagePath] } }],
      ]);
    });

    it('should delete only the raw upload if no previous profile image is set', async () => {
      const file = { path: '/profile/path' } as Express.Multer.File;

      mocks.user.get.mockResolvedValue(userStub.admin);
      mocks.user.update.mockResolvedValue({ ...userStub.admin, profileImagePath: file.path });

      await sut.createProfileImage(authStub.admin, file);

      expect(mocks.job.queue.mock.calls).toEqual([[{ name: JobName.FileDelete, data: { files: [file.path] } }]]);
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should return the new profile image info', async () => {
      const user = factory.userAdmin({ profileImagePath: '' });
      const file = { path: '/profile/new-path' } as Express.Multer.File;
      const updatedUser = { ...user, profileImagePath: file.path, profileChangedAt: new Date() };
      mocks.user.get.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue(updatedUser);

      const result = await sut.createProfileImage(factory.auth({ user }), file);

      expect(result).toEqual({
        userId: updatedUser.id,
        profileImagePath: updatedUser.profileImagePath,
        profileChangedAt: updatedUser.profileChangedAt,
      });
    });

    it('should thumbnail HEIC profile uploads through the image pipeline', async () => {
      const user = factory.userAdmin({ profileImagePath: '' });
      const file = { path: `/data/profile/${user.id}/temp-file.HEIC` } as Express.Multer.File;
      mocks.user.get.mockResolvedValue(user);
      mocks.user.update.mockImplementation((_, update) =>
        Promise.resolve({ ...user, ...update, profileChangedAt: update.profileChangedAt ?? new Date() } as UserAdmin),
      );

      await sut.createProfileImage(factory.auth({ user }), file);

      expect(mocks.videoTrim.extractFrame).not.toHaveBeenCalled();
      expect(mocks.media.decodeImage).toHaveBeenCalledWith(file.path, expect.any(Object));
      expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
        expect.anything(),
        expect.any(Object),
        expect.any(String),
      );
    });

    describe('with S3 write backend', () => {
      let mockS3Backend: { put: ReturnType<typeof vitest.fn>; getServeStrategy: ReturnType<typeof vitest.fn> };

      beforeEach(() => {
        mockS3Backend = {
          put: vi.fn().mockResolvedValue(void 0),
          getServeStrategy: vi.fn(),
        };
        (storageBackends as any).s3Backend = mockS3Backend;
        (storageBackends as any).writeBackendType = 's3';
      });

      afterEach(() => {
        (storageBackends as any).s3Backend = void 0;
        (storageBackends as any).writeBackendType = 'disk';
      });

      it('should upload profile image to S3 and store relative path', async () => {
        const user = factory.userAdmin({ profileImagePath: '' });
        const file = { path: '/data/profile/user-id/temp-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;
        // The profile image is run through the thumbnail pipeline, which generates a
        // new file named `{uuid}.{thumbnail-format}`. The default thumbnail format is webp.
        const relativeKey = getRelativeProfileImagePath(user.id, 'random-uuid.webp');

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: relativeKey, profileChangedAt: new Date() });

        await sut.createProfileImage(factory.auth({ user }), file);

        expect(mockS3Backend.put).toHaveBeenCalledWith(relativeKey, expect.anything(), {
          contentType: 'image/webp',
        });
        expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
          profileImagePath: relativeKey,
          profileChangedAt: expect.any(Date),
        });
      });

      it('should use correct content type derived from the generated thumbnail format', async () => {
        const user = factory.userAdmin({ profileImagePath: '' });
        const file = {
          path: '/data/profile/user-id/temp-file.png',
          originalname: 'avatar.png',
        } as Express.Multer.File;
        // Regardless of upload mime, the S3 content type matches the generated thumbnail
        // file extension (default: webp). This guards `mimeTypes.lookup(profileImagePath)`.
        const relativeKey = getRelativeProfileImagePath(user.id, 'random-uuid.webp');

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: relativeKey, profileChangedAt: new Date() });

        await sut.createProfileImage(factory.auth({ user }), file);

        expect(mockS3Backend.put).toHaveBeenCalledWith(relativeKey, expect.anything(), {
          contentType: 'image/webp',
        });
      });

      it('should queue deletion of local temp file after S3 upload', async () => {
        const user = factory.userAdmin({ profileImagePath: '' });
        const file = { path: '/data/profile/user-id/temp-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: 'profile/...' });

        await sut.createProfileImage(factory.auth({ user }), file);

        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [file.path] },
        });
      });

      it('should delete both old profile image and local temp file when replacing on S3', async () => {
        const user = factory.userAdmin({ profileImagePath: '/data/profile/user-id/old.jpg' });
        const file = { path: '/data/profile/user-id/new-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: 'profile/...' });

        await sut.createProfileImage(factory.auth({ user }), file);

        // After the thumbnail-pipeline refactor, the S3 branch emits two FileDelete jobs:
        // 1) cleanup of the locally generated thumbnail after it is uploaded to S3,
        // 2) cleanup of the original upload + previous profile image.
        const generatedThumbnailPath = `/data/profile/${user.id}/random-uuid.webp`;
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [generatedThumbnailPath] },
        });
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [file.path, '/data/profile/user-id/old.jpg'] },
        });
      });

      it('should clean up old S3 profile image when replacing with a new S3 upload', async () => {
        const oldRelativeKey = 'profile/user-id/ab/cd/old-file.jpg';
        const user = factory.userAdmin({ profileImagePath: oldRelativeKey });
        const file = { path: '/data/profile/user-id/new-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: 'profile/...' });

        await sut.createProfileImage(factory.auth({ user }), file);

        const generatedThumbnailPath = `/data/profile/${user.id}/random-uuid.webp`;
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [generatedThumbnailPath] },
        });
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.FileDelete,
          data: { files: [file.path, oldRelativeKey] },
        });
      });

      it('should not update DB if S3 upload fails', async () => {
        const user = factory.userAdmin({ profileImagePath: '' });
        const file = { path: '/data/profile/user-id/temp-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;

        mocks.user.get.mockResolvedValue(user);
        mockS3Backend.put.mockRejectedValue(new Error('S3 upload failed'));

        await expect(sut.createProfileImage(factory.auth({ user }), file)).rejects.toThrow('S3 upload failed');

        expect(mocks.user.update).not.toHaveBeenCalled();
      });

      it('should return response with relative S3 path', async () => {
        const user = factory.userAdmin({ profileImagePath: '' });
        const file = { path: '/data/profile/user-id/temp-file.jpg', originalname: 'avatar.jpg' } as Express.Multer.File;
        const relativeKey = getRelativeProfileImagePath(user.id, 'temp-file.jpg');
        const profileChangedAt = new Date();

        mocks.user.get.mockResolvedValue(user);
        mocks.user.update.mockResolvedValue({ ...user, profileImagePath: relativeKey, profileChangedAt });

        const result = await sut.createProfileImage(factory.auth({ user }), file);

        expect(result).toEqual({
          userId: user.id,
          profileImagePath: relativeKey,
          profileChangedAt,
        });
      });
    });

    it('should tell the user about the new profile image', async () => {
      const user = UserFactory.create();
      const file = { path: '/profile/path' } as Express.Multer.File;
      mocks.user.get.mockResolvedValue(user);
      mocks.user.update.mockResolvedValue({ ...user, profileImagePath: file.path });

      await sut.createProfileImage(AuthFactory.create(user), file);

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser(), Resource.user(user)] });
    });
  });

  describe('deleteProfileImage', () => {
    it('should send an http error has no profile image', async () => {
      mocks.user.get.mockResolvedValue(userStub.admin);

      await expect(sut.deleteProfileImage(authStub.admin)).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.resource.send).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should delete the profile image if user has one', async () => {
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });
      const files = [user.profileImagePath];

      mocks.user.get.mockResolvedValue(user);

      await sut.deleteProfileImage(authStub.admin);

      expect(mocks.job.queue.mock.calls).toEqual([[{ name: JobName.FileDelete, data: { files } }]]);
    });

    it('should update user to remove profile image path', async () => {
      const user = factory.userAdmin({ profileImagePath: '/path/to/profile.jpg' });
      mocks.user.get.mockResolvedValue(user);

      await sut.deleteProfileImage(factory.auth({ user }));

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        profileImagePath: '',
        profileChangedAt: expect.any(Date),
      });
    });

    it('should throw if user is not found', async () => {
      mocks.user.get.mockResolvedValue(void 0);

      await expect(sut.deleteProfileImage(authStub.admin)).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should queue deletion of S3 profile image (relative path)', async () => {
      const s3Path = 'profile/user-id/ab/cd/photo.jpg';
      const user = factory.userAdmin({ profileImagePath: s3Path });
      mocks.user.get.mockResolvedValue(user);

      await sut.deleteProfileImage(factory.auth({ user }));

      expect(mocks.user.update).toHaveBeenCalledWith(user.id, {
        profileImagePath: '',
        profileChangedAt: expect.any(Date),
      });
      // FileDelete handler uses backendFor to route relative paths to S3
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.FileDelete,
        data: { files: [s3Path] },
      });
    });

    it('should tell the user about the removed profile image', async () => {
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });
      mocks.user.get.mockResolvedValue(user);

      await sut.deleteProfileImage(AuthFactory.create(user));

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myUser(), Resource.user(user)] });
    });
  });

  describe('getUserProfileImage', () => {
    it('should throw an error if the user does not exist', async () => {
      mocks.user.get.mockResolvedValue(void 0);

      await expect(sut.getProfileImage(userStub.admin.id)).rejects.toBeInstanceOf(NotFoundException);

      expect(mocks.user.get).toHaveBeenCalledWith(userStub.admin.id, {});
    });

    it('should throw an error if the user does not have a picture', async () => {
      mocks.user.get.mockResolvedValue(userStub.admin);

      await expect(sut.getProfileImage(userStub.admin.id)).rejects.toBeInstanceOf(NotFoundException);

      expect(mocks.user.get).toHaveBeenCalledWith(userStub.admin.id, {});
    });

    it('should return the profile picture', async () => {
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.jpg' });
      mocks.user.get.mockResolvedValue(user);

      await expect(sut.getProfileImage(user.id)).resolves.toEqual(
        new ImmichFileResponse({
          path: '/path/to/profile.jpg',
          contentType: 'image/jpeg',
          cacheControl: CacheControl.None,
        }),
      );

      expect(mocks.user.get).toHaveBeenCalledWith(user.id, {});
    });

    it('should return the profile picture with the content-type matching the stored file', async () => {
      const user = UserFactory.create({ profileImagePath: '/path/to/profile.webp' });
      mocks.user.get.mockResolvedValue(user);

      await expect(sut.getProfileImage(user.id)).resolves.toEqual(
        new ImmichFileResponse({
          path: '/path/to/profile.webp',
          contentType: 'image/webp',
          cacheControl: CacheControl.None,
        }),
      );
    });

    it('should serve profile image from S3 backend when path is relative', async () => {
      const s3Path = 'profile/user-id/ab/cd/photo.jpg';
      const user = UserFactory.create({ profileImagePath: s3Path });
      mocks.user.get.mockResolvedValue(user);

      const result = await sut.getProfileImage(user.id);

      expect(result).toBeDefined();
      expect(mocks.user.get).toHaveBeenCalledWith(user.id, {});
    });
  });

  describe('getLicense', () => {
    it('should return the license when it exists', async () => {
      const activatedAt = new Date().toISOString();
      mocks.user.getMetadata.mockResolvedValue([
        {
          key: UserMetadataKey.License,
          value: {
            licenseKey: 'IMCL-license-key',
            activationKey: 'activation-key',
            activatedAt,
          },
        },
      ]);

      const result = await sut.getLicense(authStub.user1);

      expect(result).toEqual({
        licenseKey: 'IMCL-license-key',
        activationKey: 'activation-key',
        activatedAt: new Date(activatedAt),
      });
    });

    it('should throw NotFoundException when no license exists', async () => {
      mocks.user.getMetadata.mockResolvedValue([]);

      await expect(sut.getLicense(authStub.user1)).rejects.toBeInstanceOf(NotFoundException);
    });

    it('should ignore non-license metadata entries', async () => {
      mocks.user.getMetadata.mockResolvedValue([{ key: UserMetadataKey.Preferences, value: {} }] as any);

      await expect(sut.getLicense(authStub.user1)).rejects.toBeInstanceOf(NotFoundException);
    });
  });

  describe('getOnboarding', () => {
    it('should return isOnboarded false when no onboarding metadata exists', async () => {
      mocks.user.getMetadata.mockResolvedValue([]);

      const result = await sut.getOnboarding(authStub.user1);

      expect(result).toEqual({ isOnboarded: false });
    });

    it('should return onboarding status when metadata exists', async () => {
      mocks.user.getMetadata.mockResolvedValue([
        { key: UserMetadataKey.Onboarding, value: { isOnboarded: true } },
      ] as any);

      const result = await sut.getOnboarding(authStub.user1);

      expect(result).toEqual({ isOnboarded: true });
    });
  });

  describe('setOnboarding', () => {
    it('should set onboarding status', async () => {
      mocks.user.upsertMetadata.mockResolvedValue();

      const result = await sut.setOnboarding(authStub.user1, { isOnboarded: true });

      expect(result).toEqual({ isOnboarded: true });
      expect(mocks.user.upsertMetadata).toHaveBeenCalledWith(authStub.user1.user.id, {
        key: UserMetadataKey.Onboarding,
        value: { isOnboarded: true },
      });
    });

    it('should set onboarding to false', async () => {
      mocks.user.upsertMetadata.mockResolvedValue();

      const result = await sut.setOnboarding(authStub.user1, { isOnboarded: false });

      expect(result).toEqual({ isOnboarded: false });
    });
  });

  describe('deleteOnboarding', () => {
    it('should delete onboarding metadata', async () => {
      await sut.deleteOnboarding(authStub.admin);

      expect(mocks.user.deleteMetadata).toHaveBeenCalledWith(authStub.admin.user.id, UserMetadataKey.Onboarding);
    });
  });

  describe('handleQueueUserDelete', () => {
    it('should skip users not ready for deletion', async () => {
      mocks.user.getDeletedAfter.mockResolvedValue([]);

      await sut.handleUserDeleteCheck();

      expect(mocks.user.getDeletedAfter).toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).toHaveBeenCalledWith([]);
    });

    it('should queue user ready for deletion', async () => {
      const user = UserFactory.create();
      mocks.user.getDeletedAfter.mockResolvedValue([{ id: user.id }]);

      await sut.handleUserDeleteCheck();

      expect(mocks.user.getDeletedAfter).toHaveBeenCalled();
      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.UserDelete, data: { id: user.id } }]);
    });

    it('should queue multiple users for deletion', async () => {
      const user1 = factory.user();
      const user2 = factory.user();
      mocks.user.getDeletedAfter.mockResolvedValue([{ id: user1.id }, { id: user2.id }]);

      await sut.handleUserDeleteCheck();

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.UserDelete, data: { id: user1.id } },
        { name: JobName.UserDelete, data: { id: user2.id } },
      ]);
    });

    it('should return JobStatus.Success', async () => {
      mocks.user.getDeletedAfter.mockResolvedValue([]);

      const result = await sut.handleUserDeleteCheck();

      expect(result).toBe(JobStatus.Success);
    });
  });

  describe('handleUserDelete', () => {
    it('should skip users not ready for deletion', async () => {
      const user = { id: 'user-1', deletedAt: makeDeletedAt(5) } as UserAdmin;

      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id });

      expect(mocks.storage.unlinkDir).not.toHaveBeenCalled();
      expect(mocks.user.delete).not.toHaveBeenCalled();
    });

    it('should delete the user and associated assets', async () => {
      const user = { id: 'deleted-user', deletedAt: makeDeletedAt(10) } as UserAdmin;
      const options = { force: true, recursive: true };

      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id });

      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(
        expect.stringContaining('/data/library/deleted-user'),
        options,
      );
      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(
        expect.stringContaining('/data/upload/deleted-user'),
        options,
      );
      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(
        expect.stringContaining('/data/profile/deleted-user'),
        options,
      );
      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(
        expect.stringContaining('/data/thumbs/deleted-user'),
        options,
      );
      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(
        expect.stringContaining('/data/encoded-video/deleted-user'),
        options,
      );
      expect(mocks.album.deleteAll).toHaveBeenCalledWith(user.id);
      expect(mocks.user.delete).toHaveBeenCalledWith(user, true);
    });

    it('should delete the library path for a storage label', async () => {
      const user = { id: 'deleted-user', deletedAt: makeDeletedAt(10), storageLabel: 'admin' } as UserAdmin;

      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id });

      const options = { force: true, recursive: true };

      expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(expect.stringContaining('data/library/admin'), options);
    });

    it('should return early if user is not found', async () => {
      mocks.user.get.mockResolvedValue(void 0);

      await sut.handleUserDelete({ id: 'non-existent' });

      expect(mocks.storage.unlinkDir).not.toHaveBeenCalled();
      expect(mocks.user.delete).not.toHaveBeenCalled();
      expect(mocks.album.deleteAll).not.toHaveBeenCalled();
    });

    it('should force delete user even if not ready for deletion', async () => {
      const user = { id: 'force-delete-user', deletedAt: makeDeletedAt(1) } as UserAdmin;

      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id, force: true });

      expect(mocks.storage.unlinkDir).toHaveBeenCalledTimes(5);
      expect(mocks.album.deleteAll).toHaveBeenCalledWith(user.id);
      expect(mocks.user.delete).toHaveBeenCalledWith(user, true);
    });

    it('should emit UserDelete event after deletion', async () => {
      const user = { id: 'deleted-user', deletedAt: makeDeletedAt(10) } as UserAdmin;
      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id });

      expect(mocks.event.emit).toHaveBeenCalledWith('UserDelete', user);
    });

    it('should force delete user without deletedAt set', async () => {
      const user = { id: 'force-user', deletedAt: null } as UserAdmin;

      mocks.user.get.mockResolvedValue(user);

      await sut.handleUserDelete({ id: user.id, force: true });

      expect(mocks.storage.unlinkDir).toHaveBeenCalledTimes(5);
      expect(mocks.user.delete).toHaveBeenCalledWith(user, true);
    });

    describe('with S3 write backend', () => {
      let mockS3Backend: { deletePrefix: ReturnType<typeof vitest.fn> };

      beforeEach(() => {
        mockS3Backend = { deletePrefix: vi.fn().mockResolvedValue(void 0) };
        (storageBackends as any).s3Backend = mockS3Backend;
        mocks.storageMigration.hasOtherOwnerFilesUnderPrefix.mockResolvedValue(false);
      });

      afterEach(() => {
        (storageBackends as any).s3Backend = void 0;
      });

      it('should delete the five user-scoped S3 prefixes in addition to disk folders', async () => {
        const user = { id: 'deleted-s3-user', deletedAt: makeDeletedAt(10) } as UserAdmin;
        mocks.user.get.mockResolvedValue(user);

        await sut.handleUserDelete({ id: user.id });

        expect(mocks.storage.unlinkDir).toHaveBeenCalledTimes(5);
        expect(mocks.storageMigration.hasOtherOwnerFilesUnderPrefix).toHaveBeenCalledExactlyOnceWith(
          `library/${user.id}/`,
          user.id,
        );
        expect(mockS3Backend.deletePrefix.mock.calls).toEqual([
          [`library/${user.id}/`],
          [`upload/${user.id}/`],
          [`profile/${user.id}/`],
          [`thumbs/${user.id}/`],
          [`encoded-video/${user.id}/`],
        ]);
      });

      it('should delete the S3 library prefix under the storage label, as the disk library folder', async () => {
        // the storage template and a disk-to-S3 storage migration write originals to library/<label>/
        const user = { id: 'deleted-s3-user', deletedAt: makeDeletedAt(10), storageLabel: 'admin' } as UserAdmin;
        mocks.user.get.mockResolvedValue(user);

        await sut.handleUserDelete({ id: user.id });

        expect(mocks.storage.unlinkDir).toHaveBeenCalledWith(expect.stringContaining('data/library/admin'), {
          force: true,
          recursive: true,
        });
        expect(mockS3Backend.deletePrefix).toHaveBeenCalledWith('library/admin/');
        expect(mockS3Backend.deletePrefix).not.toHaveBeenCalledWith(`library/${user.id}/`);
        expect(mockS3Backend.deletePrefix).not.toHaveBeenCalledWith(expect.stringMatching(/^backups/));
      });

      it('should keep the S3 library prefix while another user has assets stored under the label', async () => {
        // the label was changed without running the template migration and handed to this user: library/admin/
        // still holds the first user's live originals
        const user = { id: 'deleted-s3-user', deletedAt: makeDeletedAt(10), storageLabel: 'admin' } as UserAdmin;
        mocks.user.get.mockResolvedValue(user);
        mocks.storageMigration.hasOtherOwnerFilesUnderPrefix.mockResolvedValue(true);

        await sut.handleUserDelete({ id: user.id });

        expect(mocks.storageMigration.hasOtherOwnerFilesUnderPrefix).toHaveBeenCalledExactlyOnceWith(
          'library/admin/',
          user.id,
        );
        expect(mockS3Backend.deletePrefix.mock.calls).toEqual([
          [`upload/${user.id}/`],
          [`profile/${user.id}/`],
          [`thumbs/${user.id}/`],
          [`encoded-video/${user.id}/`],
        ]);
        expect(mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining('Skipped S3 prefix library/admin/'));
        expect(mocks.user.delete).toHaveBeenCalledWith(user, true);
      });

      it('should still attempt remaining prefixes, disk deletion, and DB cleanup when one S3 prefix fails', async () => {
        const user = { id: 'partial-fail-user', deletedAt: makeDeletedAt(10) } as UserAdmin;
        mocks.user.get.mockResolvedValue(user);
        mockS3Backend.deletePrefix
          .mockResolvedValueOnce(void 0)
          .mockRejectedValueOnce(new Error('throttled'))
          .mockResolvedValueOnce(void 0)
          .mockResolvedValueOnce(void 0)
          .mockResolvedValueOnce(void 0);

        await sut.handleUserDelete({ id: user.id });

        expect(mockS3Backend.deletePrefix).toHaveBeenCalledTimes(5);
        expect(mocks.storage.unlinkDir).toHaveBeenCalledTimes(5);
        expect(mocks.album.deleteAll).toHaveBeenCalledWith(user.id);
        expect(mocks.user.delete).toHaveBeenCalledWith(user, true);
        expect(mocks.event.emit).toHaveBeenCalledWith('UserDelete', user);
      });
    });

    it('should not reach any S3 backend when S3 is not configured (regression guard)', async () => {
      const user = { id: 'disk-only-user', deletedAt: makeDeletedAt(10) } as UserAdmin;
      mocks.user.get.mockResolvedValue(user);
      expect((storageBackends as any).s3Backend).toBeUndefined();

      await sut.handleUserDelete({ id: user.id });

      expect(mocks.storage.unlinkDir).toHaveBeenCalledTimes(5);
      expect((storageBackends as any).s3Backend).toBeUndefined();
      expect(mocks.storageMigration.hasOtherOwnerFilesUnderPrefix).not.toHaveBeenCalled();
    });

    it('should emit AlbumDelete for each owned album before albumRepository.deleteAll (faces F2)', async () => {
      const user = { id: 'user-with-albums', deletedAt: makeDeletedAt(10) } as UserAdmin;
      const ownedAlbumIds = ['album-f2-1', 'album-f2-2'];

      mocks.user.get.mockResolvedValue(user);
      mocks.album.getAllIds.mockResolvedValue(ownedAlbumIds);

      const callOrder: string[] = [];
      mocks.event.emit.mockImplementation(((event: string) => {
        callOrder.push(`emit:${event}`);
      }) as any);
      mocks.album.deleteAll.mockImplementation(() => {
        callOrder.push('deleteAll');
        return Promise.resolve();
      });

      await sut.handleUserDelete({ id: user.id, force: true });

      // AlbumDelete must be emitted once per owned album
      expect(mocks.event.emit).toHaveBeenCalledWith('AlbumDelete', { albumId: 'album-f2-1' });
      expect(mocks.event.emit).toHaveBeenCalledWith('AlbumDelete', { albumId: 'album-f2-2' });

      // All AlbumDelete emits must precede deleteAll
      const firstAlbumDeleteIndex = callOrder.indexOf('emit:AlbumDelete');
      const deleteAllIndex = callOrder.indexOf('deleteAll');
      expect(firstAlbumDeleteIndex).toBeGreaterThanOrEqual(0);
      expect(deleteAllIndex).toBeGreaterThan(firstAlbumDeleteIndex);
    });
  });

  describe('onAssetCreate', () => {
    it('should update usage by the uploaded file size', async () => {
      const asset = AssetFactory.create({ ownerId: authStub.user1.user.id });
      const file = {
        uuid: 'random-uuid',
        checksum: Buffer.from('file hash', 'utf8'),
        originalPath: 'fake_path/asset_1.jpeg',
        originalName: 'asset_1.jpeg',
        size: 42,
      };

      await sut.onAssetCreate({ asset, file });

      expect(mocks.user.updateUsage).toHaveBeenCalledWith(asset.ownerId, file.size);
    });
  });

  describe('handleUserSyncUsage', () => {
    afterEach(() => {
      (storageBackends as any).s3Backend = undefined;
    });

    it('should sync usage from S3 prefixes and existing disk folders', async () => {
      const user = factory.userAdmin({ id: 'user-id', storageLabel: 'storage-label' });
      const s3Backend = {
        getPrefixUsage: vi
          .fn()
          .mockResolvedValueOnce(100)
          .mockResolvedValueOnce(200)
          .mockResolvedValueOnce(300)
          .mockResolvedValueOnce(400)
          .mockResolvedValueOnce(500),
      };
      (storageBackends as any).s3Backend = s3Backend;
      mocks.systemMetadata.get.mockResolvedValue({ storageUsage: { includeDerivatives: true } });
      mocks.user.getList.mockResolvedValue([user]);
      mocks.galleryAsset.getExternalAssetIds.mockResolvedValue(new Set<string>());
      mocks.storageUsage.getFolderSize
        .mockResolvedValueOnce(10)
        .mockResolvedValueOnce(20)
        .mockResolvedValueOnce(30)
        .mockResolvedValueOnce(40)
        .mockResolvedValueOnce(50);

      await sut.handleUserSyncUsage();

      expect(mocks.storageUsage.getFolderSize.mock.calls).toEqual([
        ['/data/library/storage-label'],
        ['/data/upload/user-id'],
        ['/data/profile/user-id'],
        ['/data/thumbs/user-id', expect.any(Function)],
        ['/data/encoded-video/user-id', expect.any(Function)],
      ]);
      expect(s3Backend.getPrefixUsage.mock.calls).toEqual([
        ['library/storage-label/'],
        ['upload/user-id/'],
        ['profile/user-id/'],
        ['thumbs/user-id/', expect.any(Function)],
        ['encoded-video/user-id/', expect.any(Function)],
      ]);
      expect(mocks.storageUsage.setUsage).toHaveBeenCalledWith(user.id, 1650);
    });

    it('should sync disk usage from all managed user folders', async () => {
      const user = factory.userAdmin({ id: 'user-id', storageLabel: 'storage-label' });
      mocks.systemMetadata.get.mockResolvedValue({ storageUsage: { includeDerivatives: true } });
      mocks.user.getList.mockResolvedValue([user]);
      mocks.galleryAsset.getExternalAssetIds.mockResolvedValue(new Set<string>());
      mocks.storageUsage.getFolderSize
        .mockResolvedValueOnce(100)
        .mockResolvedValueOnce(200)
        .mockResolvedValueOnce(300)
        .mockResolvedValueOnce(400)
        .mockResolvedValueOnce(500);

      await sut.handleUserSyncUsage();

      expect(mocks.storageUsage.getFolderSize.mock.calls).toEqual([
        ['/data/library/storage-label'],
        ['/data/upload/user-id'],
        ['/data/profile/user-id'],
        ['/data/thumbs/user-id', expect.any(Function)],
        ['/data/encoded-video/user-id', expect.any(Function)],
      ]);
      expect(mocks.storageUsage.setUsage).toHaveBeenCalledWith(user.id, 1500);
    });

    it('should return JobStatus.Success', async () => {
      mocks.user.getList.mockResolvedValue([]);

      const result = await sut.handleUserSyncUsage();

      expect(result).toBe(JobStatus.Success);
    });

    it('should write the walked figure into quota usage and skip the originals-only statement', async () => {
      const user = factory.userAdmin({ id: 'user-id', storageLabel: 'storage-label' });
      mocks.systemMetadata.get.mockResolvedValue({ storageUsage: { includeDerivatives: true } });
      mocks.user.getList.mockResolvedValue([user]);
      mocks.galleryAsset.getExternalAssetIds.mockResolvedValue(new Set<string>());
      mocks.storageUsage.getFolderSize.mockResolvedValue(100);

      await expect(sut.handleUserSyncUsage()).resolves.toBe(JobStatus.Success);

      expect(mocks.storageUsage.setUsage).toHaveBeenCalledWith(user.id, 500);
      // Both write quotaUsageInBytes, so running upstream's statement as well would overwrite the
      // walked figure with the originals-only one.
      expect(mocks.user.syncUsage).not.toHaveBeenCalled();
    });

    it('should skip the physical walk entirely when the toggle is off', async () => {
      const user = factory.userAdmin({ id: 'user-id', storageLabel: 'storage-label' });
      mocks.systemMetadata.get.mockResolvedValue({ storageUsage: { includeDerivatives: false } });
      mocks.user.getList.mockResolvedValue([user]);

      await expect(sut.handleUserSyncUsage()).resolves.toBe(JobStatus.Success);

      // the nightly job syncs every user, so the repository is called without an id filter
      expect(mocks.user.syncUsage).toHaveBeenCalledWith(undefined);
      expect(mocks.storageUsage.getFolderSize).not.toHaveBeenCalled();
      expect(mocks.storageUsage.setUsage).not.toHaveBeenCalled();
    });

    it('should exclude derivatives belonging to external library assets', async () => {
      const externalId = '0f9b1e2c-4a5d-4c8e-9f10-2b3c4d5e6f70';
      const user = factory.userAdmin({ id: 'user-id', storageLabel: 'storage-label' });
      mocks.systemMetadata.get.mockResolvedValue({ storageUsage: { includeDerivatives: true } });
      mocks.user.getList.mockResolvedValue([user]);
      mocks.galleryAsset.getExternalAssetIds.mockResolvedValue(new Set([externalId]));
      mocks.storageUsage.getFolderSize.mockResolvedValue(0);

      await sut.handleUserSyncUsage();

      const thumbsCall = mocks.storageUsage.getFolderSize.mock.calls.find(([folder]) => folder.includes('thumbs'))!;
      const shouldCount = thumbsCall[1] as (filename: string) => boolean;
      expect(shouldCount(`${externalId}_preview.webp`)).toBe(false);
      expect(shouldCount('0f9b1e2c-4a5d-4c8e-9f10-2b3c4d5e6f71_preview.webp')).toBe(true);
      expect(shouldCount('segment-00001.ts')).toBe(true);
    });
  });

  describe('setLicense', () => {
    it('should save client license if valid', async () => {
      const license = { licenseKey: 'IMCL-license-key', activationKey: 'activation-key' };

      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.setLicense(authStub.user1, license);

      expect(mocks.user.upsertMetadata).toHaveBeenCalledWith(authStub.user1.user.id, {
        key: UserMetadataKey.License,
        value: expect.any(Object),
      });
    });

    it('should save server license as client if valid', async () => {
      const license = { licenseKey: 'IMSV-license-key', activationKey: 'activation-key' };

      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.setLicense(authStub.user1, license);

      expect(mocks.user.upsertMetadata).toHaveBeenCalledWith(authStub.user1.user.id, {
        key: UserMetadataKey.License,
        value: expect.any(Object),
      });
    });

    it('should not save license if invalid', async () => {
      const license = { licenseKey: 'license-key', activationKey: 'activation-key' };
      const call = sut.setLicense(authStub.admin, license);

      mocks.user.upsertMetadata.mockResolvedValue();

      await expect(call).rejects.toThrowError('Invalid license key');

      expect(mocks.user.upsertMetadata).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should tell the user about the new license', async () => {
      const user = UserFactory.create();
      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.setLicense(AuthFactory.create(user), {
        licenseKey: 'IMCL-license-key',
        activationKey: 'activation-key',
      });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myLicense()] });
    });

    it('should throw error when both client and server license verification fail', async () => {
      const license = { licenseKey: 'IMCL-license-key', activationKey: 'activation-key' };
      mocks.crypto.verifySha256.mockReturnValue(false);

      await expect(sut.setLicense(authStub.user1, license)).rejects.toThrowError('Invalid license key');
      expect(mocks.user.upsertMetadata).not.toHaveBeenCalled();
    });

    it('should return the activated license with activatedAt date', async () => {
      const license = { licenseKey: 'IMCL-license-key', activationKey: 'activation-key' };
      mocks.user.upsertMetadata.mockResolvedValue();

      const result = await sut.setLicense(authStub.user1, license);

      expect(result).toEqual({
        licenseKey: 'IMCL-license-key',
        activationKey: 'activation-key',
        activatedAt: expect.any(Date),
      });
    });

    it('should store activatedAt as ISO string in metadata', async () => {
      const license = { licenseKey: 'IMCL-license-key', activationKey: 'activation-key' };
      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.setLicense(authStub.user1, license);

      expect(mocks.user.upsertMetadata).toHaveBeenCalledWith(authStub.user1.user.id, {
        key: UserMetadataKey.License,
        value: {
          licenseKey: 'IMCL-license-key',
          activationKey: 'activation-key',
          activatedAt: expect.any(String),
        },
      });
    });
  });

  describe('deleteLicense', () => {
    it('should delete license', async () => {
      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.deleteLicense(authStub.admin);

      expect(mocks.user.upsertMetadata).not.toHaveBeenCalled();
    });

    it('should call deleteMetadata with the correct key', async () => {
      await sut.deleteLicense(authStub.admin);

      expect(mocks.user.deleteMetadata).toHaveBeenCalledWith(authStub.admin.user.id, UserMetadataKey.License);
    });

    it('should tell the user about the removed license', async () => {
      const user = UserFactory.create();
      mocks.user.deleteMetadata.mockResolvedValue();

      await sut.deleteLicense(AuthFactory.create(user));

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myLicense()] });
    });
  });

  describe('setOnboarding', () => {
    it('should tell the user about the changed onboarding', async () => {
      const user = UserFactory.create();
      mocks.user.upsertMetadata.mockResolvedValue();

      await sut.setOnboarding(AuthFactory.create(user), { isOnboarded: true });

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myOnboarding()] });
    });
  });

  describe('deleteOnboarding', () => {
    it('should tell the user about the reset onboarding', async () => {
      const user = UserFactory.create();
      mocks.user.deleteMetadata.mockResolvedValue();

      await sut.deleteOnboarding(AuthFactory.create(user));

      expectResourceEvents(mocks, { userIds: [user.id], changed: [Resource.myOnboarding()] });
    });
  });
});
