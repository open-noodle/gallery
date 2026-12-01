export const isPostgresUniqueViolation = (error: unknown) => (error as { code?: string } | null)?.code === '23505';
