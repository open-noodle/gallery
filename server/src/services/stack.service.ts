import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import { BulkIdsDto } from 'src/dtos/asset-ids.response.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { StackCreateDto, StackResponseDto, StackSearchDto, StackUpdateDto, mapStack } from 'src/dtos/stack.dto.js';
import { Permission } from 'src/enum.js';
import { privateAssetHidden } from 'src/gallery/utils/album-private.js';
import { privateViewer, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { privateViewerArgs, viewerArgs } from 'src/gallery/utils/private-where.js';
import { isStackPrimaryFor } from 'src/gallery/utils/stack-private.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';
import { findOrFail } from 'src/utils/misc.js';
import { UUIDAssetIDParamDto } from 'src/validation.js';

@Injectable()
export class StackService extends BaseService {
  async search(auth: AuthDto, dto: StackSearchDto): Promise<StackResponseDto[]> {
    const stacks = await this.stackRepository.search(
      {
        ownerId: auth.user.id,
        primaryAssetId: dto.primaryAssetId,
      },
      auth.user.id,
      ...privateViewerArgs(auth),
    );

    return stacks.map((stack) => mapStack(stack, { auth }));
  }

  async create(auth: AuthDto, dto: StackCreateDto): Promise<StackResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetUpdate, ids: dto.assetIds });

    // #734: stacking is owner-only filing — StackUpdate/StackDelete are stack-owner-only, so a
    // stack created over someone else's assets would leave the asset owner unable to manage it.
    // AssetDelete is the pure owner arm (checkOwnerAccess, same hasElevatedPermission as the
    // AssetUpdate gate). Kept explicit so the rule never depends on how AssetUpdate is granted.
    const ownedIds = await this.checkAccess({ auth, permission: Permission.AssetDelete, ids: dto.assetIds });
    if (ownedIds.size !== new Set(dto.assetIds).size) {
      throw new ForbiddenException('Stacks can only be created from assets you own');
    }

    const stack = await this.stackRepository.create(
      { ownerId: auth.user.id },
      dto.assetIds,
      auth.user.id,
      ...privateViewerArgs(auth),
    );
    this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.stacks()] });

    await this.eventRepository.emit('StackCreate', { stackId: stack.id, userId: auth.user.id });

    return mapStack(stack, { auth });
  }

  async get(auth: AuthDto, id: string): Promise<StackResponseDto> {
    await this.requireAccess({ auth, permission: Permission.StackRead, ids: [id] });
    const stack = await this.findOrFail(id, auth.user.id, privateViewer(auth));
    return mapStack(stack, { auth });
  }

  async update(auth: AuthDto, id: string, dto: StackUpdateDto): Promise<StackResponseDto> {
    await this.requireAccess({ auth, permission: Permission.StackUpdate, ids: [id] });
    const stack = await this.findOrFail(id, auth.user.id, privateViewer(auth));
    if (dto.primaryAssetId && stack.assets.every(({ id }) => id !== dto.primaryAssetId)) {
      throw new BadRequestException('Primary asset must be in the stack');
    }

    const updatedStack = await this.stackRepository.update(
      id,
      { id, primaryAssetId: dto.primaryAssetId },
      auth.user.id,
      ...privateViewerArgs(auth),
    );
    this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.stack({ id })] });

    await this.eventRepository.emit('StackUpdate', { stackId: id, userId: auth.user.id });

    return mapStack(updatedStack, { auth });
  }

  async delete(auth: AuthDto, id: string): Promise<void> {
    await this.requireAccess({ auth, permission: Permission.StackDelete, ids: [id] });
    await this.stackRepository.delete(id);
    this.resourceRepository.send({ userIds: [auth.user.id], deleted: [Resource.stack({ id })] });
    await this.eventRepository.emit('StackDelete', { stackId: id, userId: auth.user.id });
  }

  async deleteAll(auth: AuthDto, dto: BulkIdsDto): Promise<void> {
    await this.requireAccess({ auth, permission: Permission.StackDelete, ids: dto.ids });
    await this.stackRepository.deleteAll(dto.ids);
    this.resourceRepository.send({ userIds: [auth.user.id], deleted: dto.ids.map((id) => Resource.stack({ id })) });
    await this.eventRepository.emit('StackDeleteAll', { stackIds: dto.ids, userId: auth.user.id });
  }

  async removeAsset(auth: AuthDto, dto: UUIDAssetIDParamDto): Promise<void> {
    const { id: stackId, assetId } = dto;
    await this.requireAccess({ auth, permission: Permission.StackUpdate, ids: [stackId] });

    // Private mode: a photo the caller cannot see is not in the stack, as far as they can tell; it is not changed.
    const stack = (await privateAssetHidden(this.accessRepository, auth, assetId))
      ? undefined
      : await this.stackRepository.getForAssetRemoval(assetId);

    if (!stack?.id || stack.id !== stackId) {
      throw new BadRequestException('Asset not in stack');
    }

    const repositories = { access: this.accessRepository, stack: this.stackRepository };
    if (await isStackPrimaryFor(repositories, auth, { id: stackId, primaryAssetId: stack.primaryAssetId }, assetId)) {
      throw new BadRequestException("Cannot remove stack's primary asset");
    }

    await this.assetRepository.update({ id: assetId, stackId: null });
    this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.stack({ id: stackId })] });
    await this.eventRepository.emit('StackUpdate', { stackId, userId: auth.user.id });
  }

  // #763: authUserId is threaded into getById so mapStack's assets carry isFavoriteForUser.
  private findOrFail(id: string, authUserId?: string, viewer?: PrivateViewer) {
    return findOrFail(() => this.stackRepository.getById(id, authUserId, ...viewerArgs(viewer)), 'Asset stack');
  }
}
