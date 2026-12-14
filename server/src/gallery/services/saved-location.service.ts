import { BadRequestException, Injectable, NotFoundException } from '@nestjs/common';
import {
  CreateSavedLocationDto,
  type SavedLocationEntity,
  UpdateSavedLocationDto,
} from 'src/gallery/dtos/saved-location.dto.js';
import { SavedLocationRepository } from 'src/gallery/repositories/saved-location.repository.js';

@Injectable()
export class SavedLocationService {
  constructor(private repository: SavedLocationRepository) {}

  async create(userId: string, dto: CreateSavedLocationDto): Promise<SavedLocationEntity> {
    const duplicateLabel = await this.repository.findByLabel(userId, dto.label);
    if (duplicateLabel) {
      throw new BadRequestException('Место съёмки с такой подписью уже сохранено.');
    }

    const duplicateCoords = await this.repository.findDuplicateLocation(userId, dto.latitude, dto.longitude);
    if (duplicateCoords) {
      throw new BadRequestException(`Эта геопозиция уже сохранена под именем "${duplicateCoords.label}".`);
    }

    return this.repository.create(userId, dto);
  }

  async getAll(userId: string): Promise<SavedLocationEntity[]> {
    return this.repository.getAll(userId);
  }

  async update(id: string, userId: string, dto: UpdateSavedLocationDto): Promise<SavedLocationEntity> {
    const existing = await this.repository.getById(id, userId);
    if (!existing) {
      throw new NotFoundException('Сохраненное место не найдено.');
    }

    if (dto.label !== undefined) {
      const duplicateLabel = await this.repository.findByLabel(userId, dto.label, id);
      if (duplicateLabel) {
        throw new BadRequestException('Место съёмки с такой подписью уже сохранено.');
      }
    }

    const lat = dto.latitude ?? existing.latitude;
    const lon = dto.longitude ?? existing.longitude;
    if (dto.latitude !== undefined || dto.longitude !== undefined) {
      const duplicateCoords = await this.repository.findDuplicateLocation(userId, lat, lon, id);
      if (duplicateCoords) {
        throw new BadRequestException(`Эта геопозиция уже сохранена под именем "${duplicateCoords.label}".`);
      }
    }

    return this.repository.update(id, userId, dto);
  }

  async delete(id: string, userId: string): Promise<void> {
    const existing = await this.repository.getById(id, userId);
    if (!existing) {
      throw new NotFoundException('Сохраненное место не найдено.');
    }
    await this.repository.delete(id, userId);
  }

  async findByProximity(userId: string, latitude: number, longitude: number): Promise<SavedLocationEntity[]> {
    return this.repository.findByProximity(userId, latitude, longitude);
  }
}
