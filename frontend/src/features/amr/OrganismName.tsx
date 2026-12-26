import { organismParts } from './amrChartSpecs'

/**
 * An organism's name with its scientific part in italics (taxonomic
 * convention, as on the tiles); the text read out stays the plain name.
 */
export function OrganismName({ name }: { name: string }) {
  return (
    <>
      {organismParts(name).map((part, index) =>
        part.italic ? (
          <i key={index} data-slot="organism">
            {part.text}
          </i>
        ) : (
          <span key={index}>{part.text}</span>
        ),
      )}
    </>
  )
}
