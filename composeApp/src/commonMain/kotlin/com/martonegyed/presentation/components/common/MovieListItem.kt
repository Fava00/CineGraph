package com.martonegyed.presentation.components.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.martonegyed.core.util.MovieListDisplayModel


@Composable
fun MovieListItem(
    item: MovieListDisplayModel,
    posterWidth: Dp = 64.dp,
    titleFontSize: TextUnit = 16.sp,
    metaFontSize: TextUnit = 14.sp,
    supportingFontSize: TextUnit = 12.sp,
    rank: Int? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
    onTap: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (rank != null) {
            Box(Modifier.widthIn(min = 58.dp).padding(end = 8.dp), contentAlignment = Alignment.Center) {
                MovieRankBadge(rank)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.Top)
                .width(posterWidth)
                .aspectRatio(0.66f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.1f))
        ) {
            if (item.posterPath != null) {
                AsyncImage(
                    model = collectionPosterUrl(item.posterPath),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = null,
                    modifier = Modifier.align(Alignment.Center),
                    tint = Color.White.copy(alpha = 0.3f)
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f).align(Alignment.Top)) {
            Text(
                text = item.title,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontSize = titleFontSize,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.year > 0) {
                    Text(
                        text = item.year.toString(),
                        color = Color.Gray,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = metaFontSize
                    )
                }

                if (item.userRating != null && item.userRating > 0.0) {
                    Spacer(modifier = Modifier.width(12.dp))
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = "Rating",
                        tint = Color(0xFF00E054),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = item.userRating.toString(),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = metaFontSize,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            val dateLabel = when {
                !item.watchlistDate.isNullOrBlank() -> "Added ${item.watchlistDate}"
                !item.watchedDate.isNullOrBlank() -> "Watched ${item.watchedDate}"
                else -> null
            }
            if (dateLabel != null) {
                Spacer(modifier = Modifier.height(4.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    /*TODO if (item.isRewatch) {
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = "Rewatch",
                            tint = Color.Gray,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }*/

                    Text(
                        text = dateLabel,
                        color = Color.Gray.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = supportingFontSize
                    )
                }
            }
        }
    }
}
