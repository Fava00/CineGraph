package com.martonegyed.di

import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.data.remote.account.SharedCustomListsRemote
import com.martonegyed.data.remote.account.SupabasePeopleRepository
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.LibraryLifetime
import com.martonegyed.presentation.screens.people.PeopleSearchModel
import io.github.jan.supabase.SupabaseClient
import org.koin.dsl.module

fun accountModule(services: AccountServices) = module {
    single { services }
    factory<PeopleRepository> { SupabasePeopleRepository(get(), get()) }
    factory { SharedCustomListsRemote(get(), get()) }
    factory { PeopleSearchModel(get(), get<LibraryLifetime>().job) }
    if (services.isConfigured) {
        single<SupabaseClient> {
            services.client
        }
    }
}
