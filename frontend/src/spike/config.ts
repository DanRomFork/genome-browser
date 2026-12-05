import SpikePlugin from './SpikePlugin.ts'

const ASSEMBLY = 'spike'

export const viewStateOptions = {
  assembly: {
    name: ASSEMBLY,
    sequence: {
      type: 'ReferenceSequenceTrack',
      trackId: 'spike-refseq',
      adapter: {
        type: 'IndexedFastaAdapter',
        fastaLocation: { uri: '/spike/spike.fa', locationType: 'UriLocation' },
        faiLocation: { uri: '/spike/spike.fa.fai', locationType: 'UriLocation' },
      },
    },
  },
  tracks: [
    {
      type: 'FeatureTrack',
      trackId: 'spike-genes',
      name: 'Spike genes',
      assemblyNames: [ASSEMBLY],
      adapter: {
        type: 'Gff3Adapter',
        gffLocation: { uri: '/spike/genes.gff3', locationType: 'UriLocation' },
      },
    },
    {
      type: 'FeatureTrack',
      trackId: 'spike-markers',
      name: 'Spike markers',
      assemblyNames: [ASSEMBLY],
      adapter: {
        type: 'SpikeMarkerAdapter',
        endpoint: '/spike-api/features',
      },
    },
  ],
  aggregateTextSearchAdapters: [
    {
      type: 'TrixTextSearchAdapter',
      textSearchAdapterId: 'spike-index',
      ixFilePath: { uri: '/spike/trix/genes.gff3.ix', locationType: 'UriLocation' },
      ixxFilePath: { uri: '/spike/trix/genes.gff3.ixx', locationType: 'UriLocation' },
      assemblyNames: [ASSEMBLY],
    },
  ],
  defaultSession: {
    name: 'spike session',
    view: {
      id: 'spike-lgv',
      type: 'LinearGenomeView',
      tracks: [
        {
          id: 'spike-genes-track',
          type: 'FeatureTrack',
          configuration: 'spike-genes',
          displays: [
            {
              id: 'spike-genes-display',
              type: 'LinearBasicDisplay',
              configuration: 'spike-genes-LinearBasicDisplay',
            },
          ],
        },
        {
          id: 'spike-markers-track',
          type: 'FeatureTrack',
          configuration: 'spike-markers',
          displays: [
            {
              id: 'spike-markers-display',
              type: 'LinearBasicDisplay',
              configuration: 'spike-markers-LinearBasicDisplay',
            },
          ],
        },
      ],
    },
  },
  location: 'ctgA:1-3000',
  plugins: [SpikePlugin],
}
