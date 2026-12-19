import { PKG_NAME, PKG_VERSION } from '../generated/pkg-info.js'

export const DEFAULT_REGISTRY = 'http://localhost:8080'
export const CLI_VERSION: string = PKG_VERSION
export const CLI_PACKAGE_NAME: string = PKG_NAME
export const EXIT = {
  generic: 1,
  auth: 2,
  network: 3,
  filesystem: 4,
  usage: 5,
  validation: 6
} as const
