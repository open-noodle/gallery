import { Command, CommandRunner, InquirerService } from 'nest-commander';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';

// Server-local bootstrap and recovery for super-administration. Reuses upstream's `prompt-email` question set.
const askEmail = (inquirer: InquirerService) =>
  inquirer.ask<{ email: string }>('prompt-email', {}).then(({ email }) => email);

@Command({
  name: 'grant-super-admin',
  description: 'Grant Gallery super-administration to an administrator (by email)',
})
export class GrantSuperAdminCommand extends CommandRunner {
  constructor(
    private service: SuperAdministratorService,
    private inquirer: InquirerService,
  ) {
    super();
  }

  async run(): Promise<void> {
    try {
      const email = await askEmail(this.inquirer);
      const changed = await this.service.grantFromOperator(email);
      console.log(changed ? `Super-administration granted to ${email}` : `${email} already holds super-administration`);
      if (!process.env.GALLERY_SUPER_ADMIN_KEY) {
        console.log('Set GALLERY_SUPER_ADMIN_KEY and restart the server before the role can be used.');
      }
    } catch (error) {
      console.error(error instanceof Error ? error.message : error);
      console.error('Unable to grant super-administration');
    }
  }
}

@Command({
  name: 'revoke-super-admin',
  description: 'Revoke Gallery super-administration from a user (by email)',
})
export class RevokeSuperAdminCommand extends CommandRunner {
  constructor(
    private service: SuperAdministratorService,
    private inquirer: InquirerService,
  ) {
    super();
  }

  async run(): Promise<void> {
    try {
      const email = await askEmail(this.inquirer);
      const changed = await this.service.revokeFromOperator(email);
      console.log(
        changed ? `Super-administration revoked from ${email}` : `${email} did not hold super-administration`,
      );
    } catch (error) {
      console.error(error instanceof Error ? error.message : error);
      console.error('Unable to revoke super-administration');
    }
  }
}

export const galleryCommands = [GrantSuperAdminCommand, RevokeSuperAdminCommand];
