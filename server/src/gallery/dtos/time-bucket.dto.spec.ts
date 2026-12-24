import { TimeBucketAssetDto, TimeBucketCoverDto, TimeBucketDto } from 'src/dtos/time-bucket.dto.js';

describe('isPersonPage', () => {
  it.each([
    { name: 'buckets', schema: TimeBucketDto.schema, query: {} },
    { name: 'bucket', schema: TimeBucketAssetDto.schema, query: { timeBucket: '2024-01-01' } },
    { name: 'covers', schema: TimeBucketCoverDto.schema, query: { timeBuckets: ['2024-01-01'] } },
  ])('reaches the service from the $name query, and is absent unless sent', ({ schema, query }) => {
    expect(schema.parse({ ...query, isPersonPage: 'true' })).toMatchObject({ isPersonPage: true });
    expect(schema.parse(query)).not.toHaveProperty('isPersonPage');
  });
});
