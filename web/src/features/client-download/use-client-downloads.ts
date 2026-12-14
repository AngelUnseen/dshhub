import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  clientDownloadsApi,
  type AdminClientDownloadOverview,
  type ClientDownloadCatalogue,
  type ClientPlatformInput,
  type ClientReleaseInput,
  type PlatformMoveDirection,
} from '@/api/client-downloads'

export const CLIENT_DOWNLOADS_QUERY_KEY = ['client-downloads', 'latest'] as const
export const ADMIN_CLIENT_DOWNLOADS_QUERY_KEY = ['client-downloads', 'admin'] as const

/**
 * Public catalogue read; the band only needs the live package of each platform.
 *
 * <p>A failure is rendered inline by the band itself (neutral notice + retry), which is the one
 * place an anonymous visitor can act on it. The global handler is skipped so the same failure is
 * not also announced as a generic toast on a page the visitor never asked anything of.
 */
export function useClientDownloadCatalogue() {
  return useQuery<ClientDownloadCatalogue>({
    queryKey: CLIENT_DOWNLOADS_QUERY_KEY,
    queryFn: clientDownloadsApi.catalogue,
    staleTime: 5 * 60 * 1000,
    meta: { skipGlobalErrorHandler: true },
  })
}

export function useAdminClientDownloads() {
  return useQuery<AdminClientDownloadOverview>({
    queryKey: ADMIN_CLIENT_DOWNLOADS_QUERY_KEY,
    queryFn: clientDownloadsApi.adminOverview,
  })
}

/**
 * Every write changes both lists: the backstage table and the landing dropdown read the same
 * catalogue, so a publish must never leave a stale dropdown behind.
 */
function useInvalidateDownloads() {
  const queryClient = useQueryClient()
  return () => {
    void queryClient.invalidateQueries({ queryKey: ADMIN_CLIENT_DOWNLOADS_QUERY_KEY })
    void queryClient.invalidateQueries({ queryKey: CLIENT_DOWNLOADS_QUERY_KEY })
  }
}

export function useCreateClientPlatform() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: (input: ClientPlatformInput) => clientDownloadsApi.createPlatform(input),
    onSuccess: invalidate,
  })
}

export function useUpdateClientPlatform() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: ({ id, input }: { id: string; input: Omit<ClientPlatformInput, 'id'> }) =>
      clientDownloadsApi.updatePlatform(id, input),
    onSuccess: invalidate,
  })
}

export function useDeleteClientPlatform() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: (id: string) => clientDownloadsApi.deletePlatform(id),
    onSuccess: invalidate,
  })
}

export function useMoveClientPlatform() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: ({ id, direction }: { id: string; direction: PlatformMoveDirection }) =>
      clientDownloadsApi.movePlatform(id, direction),
    onSuccess: invalidate,
  })
}

export function useCreateClientRelease() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: (input: ClientReleaseInput) => clientDownloadsApi.uploadRelease(input),
    onSuccess: invalidate,
  })
}

export function useSetClientReleasePublished() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: ({ id, published }: { id: number; published: boolean }) =>
      clientDownloadsApi.setPublication(id, published),
    onSuccess: invalidate,
  })
}

export function useDeleteClientRelease() {
  const invalidate = useInvalidateDownloads()
  return useMutation({
    mutationFn: (id: number) => clientDownloadsApi.deleteRelease(id),
    onSuccess: invalidate,
  })
}
